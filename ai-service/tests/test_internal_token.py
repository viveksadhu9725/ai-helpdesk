"""Only the backend may call this service, and it proves that with a shared secret."""

from collections.abc import Iterator

import pytest
from fastapi import FastAPI
from fastapi.testclient import TestClient

from app.main import create_app
from app.security import INTERNAL_TOKEN_HEADER
from app.settings import Settings

#: The only route that answers without a token: the container's own health check and the
#: hosting platform both call it, and neither of them has one.
PUBLIC_PATHS = {"/health"}

HTTP_METHODS = {"get", "put", "post", "delete", "patch", "options", "head", "trace"}


@pytest.fixture
def client(settings: Settings) -> Iterator[TestClient]:
    with TestClient(create_app(settings)) as client:
        yield client


def test_a_call_without_the_header_is_refused(client: TestClient) -> None:
    response = client.get("/v1/ping")

    assert response.status_code == 401
    assert response.json() == {
        "code": "UNAUTHORIZED",
        "detail": "A valid X-Internal-Token header is required.",
    }


def test_a_call_with_the_wrong_token_is_refused(client: TestClient) -> None:
    response = client.get("/v1/ping", headers={"X-Internal-Token": "not-the-token"})

    assert response.status_code == 401
    assert response.json()["code"] == "UNAUTHORIZED"


def test_a_call_with_the_right_token_is_served(client: TestClient, internal_token: str) -> None:
    response = client.get("/v1/ping", headers={"X-Internal-Token": internal_token})

    assert response.status_code == 200
    assert response.json() == {"status": "ok"}


def test_a_token_that_only_starts_the_same_is_refused(
    client: TestClient, internal_token: str
) -> None:
    # Guards against comparing with "starts with" or with the first few characters.
    response = client.get("/v1/ping", headers={"X-Internal-Token": internal_token[:-1]})

    assert response.status_code == 401


def test_a_longer_token_that_contains_the_right_one_is_refused(
    client: TestClient, internal_token: str
) -> None:
    response = client.get("/v1/ping", headers={"X-Internal-Token": internal_token + "x"})

    assert response.status_code == 401


def test_a_header_that_is_not_plain_text_is_refused_rather_than_crashing(
    client: TestClient,
) -> None:
    # Header values travel as bytes and are decoded as latin-1, so a caller really can put
    # characters outside ASCII in one. A constant-time comparison of two strings raises on
    # exactly those, so the values are compared as bytes; without that this would be a 500.
    response = client.get("/v1/ping", headers={"X-Internal-Token": "tökén".encode()})

    assert response.status_code == 401


def test_an_empty_header_is_refused(client: TestClient) -> None:
    response = client.get("/v1/ping", headers={"X-Internal-Token": ""})

    assert response.status_code == 401


def operations(app: FastAPI) -> list[tuple[str, str, dict[str, object]]]:
    """Every operation the service describes, as (path, method, description of it).

    Read out of the OpenAPI document rather than off the route objects, because that document
    is what callers and Swagger UI go by: a route that is protected in the code but described
    as open is still a lie to everyone reading the description.
    """
    return [
        (path, method, operation)
        for path, methods in app.openapi()["paths"].items()
        for method, operation in methods.items()
        if method in HTTP_METHODS
    ]


def test_every_route_but_the_public_ones_asks_for_the_token(settings: Settings) -> None:
    # The guard sits on the router rather than on each route, so a route added later cannot
    # forget it. This test is what says so out loud, and what fails if a future task hangs a
    # route off the application directly.
    app = create_app(settings)

    unprotected = [
        f"{method.upper()} {path}"
        for path, method, operation in operations(app)
        if path not in PUBLIC_PATHS and not operation.get("security")
    ]

    assert unprotected == []


def test_health_is_the_only_route_that_answers_without_a_token(settings: Settings) -> None:
    # The mirror of the test above: without it, that one would also pass if every route had
    # quietly become public, or if the list above had grown.
    app = create_app(settings)

    public = sorted(
        {path for path, _, operation in operations(app) if not operation.get("security")}
    )

    assert public == sorted(PUBLIC_PATHS)


def test_the_description_tells_a_caller_which_header_to_send(settings: Settings) -> None:
    schemes = create_app(settings).openapi()["components"]["securitySchemes"]

    assert schemes["InternalToken"]["type"] == "apiKey"
    assert schemes["InternalToken"]["in"] == "header"
    assert schemes["InternalToken"]["name"] == INTERNAL_TOKEN_HEADER
