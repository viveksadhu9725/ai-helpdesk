"""/health is public and says whether the database answered."""

from collections.abc import Iterator
from contextlib import contextmanager

import pytest
from fastapi import FastAPI
from fastapi.testclient import TestClient

from app.dependencies import database_is_up
from app.main import create_app
from app.settings import Settings


@pytest.fixture
def app(settings: Settings) -> FastAPI:
    return create_app(settings)


@contextmanager
def client_seeing_database(app: FastAPI, *, answering: bool) -> Iterator[TestClient]:
    """A client whose database answers, or does not, without any database being involved.

    A context manager rather than a generator driven by a loop, so that a failing assertion
    inside the block still unwinds it and puts the application back as it was.
    """

    async def answer() -> bool:
        return answering

    app.dependency_overrides[database_is_up] = answer
    try:
        with TestClient(app) as client:
            yield client
    finally:
        app.dependency_overrides.clear()


def test_health_reports_a_working_service_when_the_database_answers(app: FastAPI) -> None:
    with client_seeing_database(app, answering=True) as client:
        response = client.get("/health")

    assert response.status_code == 200
    assert response.json() == {"status": "up", "provider": "fake", "db": True}


def test_health_reports_down_when_the_database_does_not_answer(app: FastAPI) -> None:
    with client_seeing_database(app, answering=False) as client:
        response = client.get("/health")

    # 503, so a platform that only looks at the status code still sees the trouble. The
    # body says which part is broken.
    assert response.status_code == 503
    assert response.json() == {"status": "down", "provider": "fake", "db": False}


def test_health_names_the_provider_the_service_is_running_with() -> None:
    # A deployment that quietly came up on the fake provider would otherwise look perfectly
    # healthy while answering every AI feature from a script. This is the field that shows it,
    # which is why H-022 left it out until there was a real provider to name.
    app = create_app(
        Settings(
            _env_file=None,
            database_url="postgresql://helpdesk:helpdesk@127.0.0.1:5432/helpdesk",
            internal_token="a-token",
            backend_url="http://backend.invalid",
            llm_provider="gemini",
            gemini_api_key="not-a-real-key",
            gemini_chat_model="gemini-3.5-flash-lite",
            gemini_embed_model="gemini-embedding-2",
        )
    )

    with client_seeing_database(app, answering=True) as client:
        response = client.get("/health")

    assert response.json()["provider"] == "gemini"


def test_health_says_nothing_about_whether_the_provider_itself_answers(app: FastAPI) -> None:
    # Naming it is not checking it. Asking the provider would spend a call, and quota, on every
    # health check several times a minute, for an answer that is already stale when a real
    # request arrives - and would make the container unhealthy whenever Google was busy.
    with client_seeing_database(app, answering=True) as client:
        body = client.get("/health").json()

    assert body["status"] == "up"
    assert set(body) == {"status", "provider", "db"}


def test_health_needs_no_token(app: FastAPI) -> None:
    # The container's own health check and the hosting platform call it, and neither of them
    # has a token. There is nothing in the answer worth protecting.
    with client_seeing_database(app, answering=True) as client:
        response = client.get("/health")

    assert response.status_code == 200
    assert "X-Internal-Token" not in response.request.headers
