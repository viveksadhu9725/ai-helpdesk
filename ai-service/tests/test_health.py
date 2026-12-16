"""/health is public and says whether the database answered."""

from collections.abc import Iterator

import pytest
from fastapi import FastAPI
from fastapi.testclient import TestClient

from app.dependencies import database_is_up
from app.main import create_app
from app.settings import Settings


@pytest.fixture
def app(settings: Settings) -> FastAPI:
    return create_app(settings)


def client_seeing_database(app: FastAPI, *, answering: bool) -> Iterator[TestClient]:
    """A client whose database answers, or does not, without any database being involved."""

    async def answer() -> bool:
        return answering

    app.dependency_overrides[database_is_up] = answer
    with TestClient(app) as client:
        yield client
    app.dependency_overrides.clear()


def test_health_reports_a_working_service_when_the_database_answers(app: FastAPI) -> None:
    for client in client_seeing_database(app, answering=True):
        response = client.get("/health")

        assert response.status_code == 200
        assert response.json() == {"status": "up", "db": True}


def test_health_reports_down_when_the_database_does_not_answer(app: FastAPI) -> None:
    for client in client_seeing_database(app, answering=False):
        response = client.get("/health")

        # 503, so a platform that only looks at the status code still sees the trouble. The
        # body says which part is broken.
        assert response.status_code == 503
        assert response.json() == {"status": "down", "db": False}


def test_health_needs_no_token(app: FastAPI) -> None:
    # The container's own health check and the hosting platform call it, and neither of them
    # has a token. There is nothing in the answer worth protecting.
    for client in client_seeing_database(app, answering=True):
        assert client.get("/health").status_code == 200
        assert "X-Internal-Token" not in client.get("/health").request.headers
