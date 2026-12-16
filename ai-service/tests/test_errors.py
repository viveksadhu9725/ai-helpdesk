"""Every failure this service answers with has the same shape, whoever raised it."""

from collections.abc import Iterator

import pytest
from fastapi.testclient import TestClient

from app.main import create_app
from app.settings import Settings


@pytest.fixture
def client(settings: Settings) -> Iterator[TestClient]:
    with TestClient(create_app(settings)) as client:
        yield client


def test_an_unknown_path_is_answered_with_a_code(client: TestClient) -> None:
    # Raised by the framework, not by this service's own code, and still shaped the same way:
    # a caller never has to tell two error formats apart.
    response = client.get("/v1/no-such-thing")

    assert response.status_code == 404
    assert response.json() == {"code": "NOT_FOUND", "detail": "Not Found"}


def test_a_method_that_does_not_exist_is_answered_with_a_code(
    client: TestClient, internal_token: str
) -> None:
    response = client.post("/health", headers={"X-Internal-Token": internal_token})

    assert response.status_code == 405
    assert response.json()["code"] == "METHOD_NOT_ALLOWED"
