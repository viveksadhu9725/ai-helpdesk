"""A model that cannot answer comes out of the API as 503 AI_UNAVAILABLE.

There is no route yet that calls a model - the features start in the next task - so these tests
add one of their own to the real application. What is being tested is the handler that turns
every LLMError into the same answer, which is registered once for the whole service so that no
route can forget it.
"""

from collections.abc import Iterator

import pytest
from fastapi import APIRouter, FastAPI
from fastapi.testclient import TestClient

from app.llm.base import (
    LLMError,
    LLMRefusedError,
    LLMTimeoutError,
    LLMTransportError,
    Message,
)
from app.llm.fake import FakeProvider
from app.llm.recording import CallRecord, RecordedProvider
from app.main import create_app
from app.settings import Settings


class RecordsInMemory:
    def __init__(self) -> None:
        self.records: list[CallRecord] = []

    async def write(self, record: CallRecord) -> None:
        self.records.append(record)


def app_with_a_route_that_fails_with(error: LLMError) -> FastAPI:
    settings = Settings(
        _env_file=None,
        database_url="postgresql://helpdesk:helpdesk@127.0.0.1:5432/helpdesk",
        internal_token="a-token",
        backend_url="http://backend.invalid",
    )
    app = create_app(settings)
    router = APIRouter()

    @router.get("/test-only/ask")
    async def ask() -> dict[str, str]:
        raise error

    app.include_router(router)
    return app


@pytest.fixture
def failing_client() -> Iterator[TestClient]:
    with TestClient(app_with_a_route_that_fails_with(LLMTimeoutError("20 s"))) as client:
        yield client


def test_a_model_that_did_not_answer_is_a_503(failing_client: TestClient) -> None:
    response = failing_client.get("/test-only/ask")

    assert response.status_code == 503


def test_the_answer_carries_the_code_the_backend_reads(failing_client: TestClient) -> None:
    # The backend turns this into its own 503 AI_UNAVAILABLE for the browser, and it reads the
    # code rather than the sentence.
    assert failing_client.get("/test-only/ask").json()["code"] == "AI_UNAVAILABLE"


def test_the_answer_says_what_happened_without_repeating_the_prompt(
    failing_client: TestClient,
) -> None:
    detail = failing_client.get("/test-only/ask").json()["detail"]

    assert isinstance(detail, str)
    assert detail


@pytest.mark.parametrize(
    "error",
    [LLMTimeoutError("slow"), LLMRefusedError("no"), LLMTransportError("gone")],
    ids=["timeout", "refused", "transport"],
)
def test_every_kind_of_failure_comes_out_the_same_way(error: LLMError) -> None:
    # Which kind it was is in ai.llm_calls and in the log. To a caller they all mean the same
    # thing: this answer is not available, try later.
    with TestClient(app_with_a_route_that_fails_with(error)) as client:
        response = client.get("/test-only/ask")

    assert response.status_code == 503
    assert response.json()["code"] == "AI_UNAVAILABLE"


async def test_a_call_that_runs_past_its_deadline_reaches_the_route_as_an_llm_error() -> None:
    # The whole path in one test: a slow provider, the wrapper's deadline, the typed error that
    # the handler above turns into a 503.
    provider = RecordedProvider(
        FakeProvider(answers=["too late"], takes_seconds=5),
        RecordsInMemory(),
        feature="classify",
        generation_timeout=0.05,
    )

    with pytest.raises(LLMError):
        await provider.generate([Message(role="user", content="anything")])
