"""The check the container runs on itself, against a real server on the loopback address."""

import json
import threading
from collections.abc import Iterator
from http.server import BaseHTTPRequestHandler, HTTPServer

import pytest

from app import healthcheck


class Answering(BaseHTTPRequestHandler):
    """A stand-in for the service: answers /health with whatever the test asked for."""

    status_code = 200
    body: object = {"status": "up", "db": True}

    def do_GET(self) -> None:
        payload = json.dumps(self.body).encode()
        self.send_response(self.status_code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)

    def log_message(self, fmt: str, *args: object) -> None:
        """Keep the test output clean; the base class prints every request to stderr."""


@pytest.fixture
def serving(monkeypatch: pytest.MonkeyPatch) -> Iterator[None]:
    # Port 0 asks the operating system for a free one, so two test runs never collide.
    server = HTTPServer(("127.0.0.1", 0), Answering)
    monkeypatch.setenv("PORT", str(server.server_port))
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    try:
        yield
    finally:
        server.shutdown()
        thread.join(timeout=5)
        server.server_close()


def test_a_service_that_reports_itself_up_passes(serving: None) -> None:
    Answering.status_code, Answering.body = 200, {"status": "up", "db": True}

    assert healthcheck.main() == 0


def test_a_service_whose_database_is_away_fails(
    serving: None, capsys: pytest.CaptureFixture
) -> None:
    # What the service really answers when the database does not reply: 503 and a body that
    # says which part is at fault. The check has to read the body, not only the status code.
    Answering.status_code, Answering.body = 503, {"status": "down", "db": False}

    assert healthcheck.main() == 1
    assert "503" in capsys.readouterr().out


def test_an_answer_of_200_that_does_not_say_up_fails(
    serving: None, capsys: pytest.CaptureFixture
) -> None:
    # A reverse proxy or a half-started server can answer 200 with something else entirely,
    # which is the whole reason the check looks at the body.
    Answering.status_code, Answering.body = 200, {"status": "starting"}

    assert healthcheck.main() == 1
    assert "starting" in capsys.readouterr().out


def test_an_answer_that_is_not_json_fails(serving: None, capsys: pytest.CaptureFixture) -> None:
    Answering.status_code, Answering.body = 200, "not a health report"

    assert healthcheck.main() == 1
    assert "reported status" in capsys.readouterr().out


def test_nothing_listening_fails_with_a_readable_reason(
    monkeypatch: pytest.MonkeyPatch, capsys: pytest.CaptureFixture
) -> None:
    # Port 1 is reserved and nothing listens there. A platform showing this line should be
    # able to tell "not started yet" from "started and unhappy" without reading a traceback.
    monkeypatch.setenv("PORT", "1")

    assert healthcheck.main() == 1
    output = capsys.readouterr().out
    assert "could not be read" in output
    assert "Traceback" not in output


def test_the_check_asks_the_port_the_service_was_told_to_serve(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    # The platform chooses the port and passes it in PORT; the check has to follow it, or it
    # would call a perfectly healthy container unhealthy.
    monkeypatch.setenv("PORT", "10000")
    assert healthcheck.health_url() == "http://127.0.0.1:10000/health"

    monkeypatch.delenv("PORT")
    assert healthcheck.health_url() == "http://127.0.0.1:8000/health"
