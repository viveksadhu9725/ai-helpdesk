"""The service refuses to start when a setting it cannot work without is missing.

The check runs where a real start runs it: importing `app.main` is what uvicorn and the
FastAPI CLI do, so these tests import it in a separate process and read what it printed.
The process runs in an empty directory, because a `.env` beside the service or in the
repository root would otherwise supply the very values the test is taking away.
"""

import os
import subprocess
import sys
from pathlib import Path

import pytest

IMPORT_THE_APPLICATION = [sys.executable, "-c", "import app.main"]
REQUIRED = ("DATABASE_URL", "INTERNAL_TOKEN", "BACKEND_URL")
#: Enough to start, used by the tests below that are about something else.
ENOUGH = {
    "DATABASE_URL": "postgresql://helpdesk:helpdesk@127.0.0.1:5432/helpdesk",
    "INTERNAL_TOKEN": "a-token",
    "BACKEND_URL": "http://localhost:8080",
}
#: Taken out of the environment the subprocess inherits. None of these is required, but a value
#: left in a developer's shell would fail a test that is about something else.
CLEARED = (
    *REQUIRED,
    "LOG_LEVEL",
    "LLM_PROVIDER",
    "GEMINI_API_KEY",
    "GEMINI_CHAT_MODEL",
    "GEMINI_EMBED_MODEL",
    "OLLAMA_BASE_URL",
    "OLLAMA_CHAT_MODEL",
    "OLLAMA_EMBED_MODEL",
)
A_VALUE_WORTH_HIDING = "postgresql://helpdesk:a-password-nobody-should-read@localhost:5432/x"


def start(directory: Path, **environment: str) -> subprocess.CompletedProcess[str]:
    """Import the application in a process whose environment holds only what is given."""
    clean = {name: value for name, value in os.environ.items() if name not in CLEARED}
    clean.update(environment)
    return subprocess.run(
        IMPORT_THE_APPLICATION,
        cwd=directory,
        env=clean,
        capture_output=True,
        text=True,
        timeout=120,
        check=False,
    )


def test_a_start_without_any_setting_stops_and_names_every_one(tmp_path: Path) -> None:
    result = start(tmp_path)

    assert result.returncode == 1
    for name in REQUIRED:
        assert name in result.stderr
    assert "The AI service cannot start." in result.stderr
    # The point of the whole exercise: the last thing in the log is the sentence that says
    # what to set, not twenty frames from inside a settings library.
    assert "Traceback" not in result.stderr


def test_a_start_with_every_setting_succeeds(tmp_path: Path) -> None:
    # The mirror of the test above. Without it, the first one would also pass if importing
    # the application were broken for some entirely different reason.
    result = start(tmp_path, **ENOUGH)

    assert result.returncode == 0, result.stderr
    assert result.stderr == ""


@pytest.mark.parametrize("missing", REQUIRED)
def test_each_setting_on_its_own_is_enough_to_stop_the_start(tmp_path: Path, missing: str) -> None:
    given = dict(ENOUGH)
    del given[missing]

    result = start(tmp_path, **given)

    assert result.returncode == 1
    assert missing in result.stderr


def test_a_language_model_this_service_cannot_use_stops_the_start(tmp_path: Path) -> None:
    # The same rule as every other setting: better a service that will not start than one that
    # starts and fails on the first request that needs a model.
    result = start(tmp_path, **ENOUGH, LLM_PROVIDER="openai")

    assert result.returncode == 1
    assert "LLM_PROVIDER" in result.stderr
    # It has to say what to put there, not only that this is wrong.
    for valid in ("gemini", "ollama", "fake"):
        assert valid in result.stderr
    assert "Traceback" not in result.stderr


def test_a_provider_without_its_key_or_its_models_stops_the_start(tmp_path: Path) -> None:
    result = start(tmp_path, **ENOUGH, LLM_PROVIDER="gemini")

    assert result.returncode == 1
    for name in ("GEMINI_API_KEY", "GEMINI_CHAT_MODEL", "GEMINI_EMBED_MODEL"):
        assert name in result.stderr


def test_a_start_with_a_real_provider_configured_succeeds(tmp_path: Path) -> None:
    # Importing the application builds the provider, so this also proves the SDK is installed
    # and a client can be constructed without reaching the network.
    result = start(
        tmp_path,
        **ENOUGH,
        LLM_PROVIDER="gemini",
        GEMINI_API_KEY="not-a-real-key",
        GEMINI_CHAT_MODEL="gemini-3.5-flash-lite",
        GEMINI_EMBED_MODEL="gemini-embedding-2",
    )

    assert result.returncode == 0, result.stderr


def test_the_message_does_not_repeat_the_values_it_was_given(tmp_path: Path) -> None:
    # A rejected value may be a mistyped secret. The message names variables, never values.
    result = start(
        tmp_path,
        DATABASE_URL=A_VALUE_WORTH_HIDING,
        INTERNAL_TOKEN="a-token",
        BACKEND_URL="http://localhost:8080",
        LOG_LEVEL="chatty",
    )

    assert result.returncode == 1
    assert "LOG_LEVEL" in result.stderr
    assert "chatty" not in result.stderr
    assert "a-password-nobody-should-read" not in result.stderr
