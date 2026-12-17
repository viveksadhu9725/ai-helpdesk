"""Every call to a model is timed and written down, and writing it down can break nothing."""

import asyncio
import logging

import pytest

from app.llm.base import (
    EMBEDDING_DIMENSIONS,
    LLMRefusedError,
    LLMTimeoutError,
    LLMTransportError,
    Message,
    ToolCall,
    ToolSpec,
)
from app.llm.fake import FakeProvider
from app.llm.recording import CallRecord, RecordedProvider

ASK = [Message(role="user", content="Where is my refund?")]
A_TOOL = ToolSpec(name="get_ticket", description="Read one ticket", parameters={"type": "object"})


class RecordsInMemory:
    """A call log that keeps the rows instead of writing them."""

    def __init__(self) -> None:
        self.records: list[CallRecord] = []

    async def write(self, record: CallRecord) -> None:
        self.records.append(record)


class RefusesToWrite:
    """A call log that always fails, which is the case that must not break a call."""

    def __init__(self) -> None:
        self.attempts = 0

    async def write(self, record: CallRecord) -> None:
        self.attempts += 1
        raise RuntimeError("the database is away")


def recording(provider: object, log: object, **extra: object) -> RecordedProvider:
    return RecordedProvider(provider, log, feature="classify", **extra)  # type: ignore[arg-type]


async def test_a_successful_call_is_written_down_once() -> None:
    log = RecordsInMemory()
    provider = recording(FakeProvider(answers=["HIGH"]), log)

    await provider.generate(ASK)

    [record] = log.records
    assert record.feature == "classify"
    assert record.provider == "fake"
    assert record.model == "scripted"
    assert record.success is True
    assert record.error is None


async def test_what_the_call_cost_is_written_down_with_it() -> None:
    log = RecordsInMemory()
    provider = recording(FakeProvider(answers=["HIGH"]), log)

    result = await provider.generate(ASK)

    [record] = log.records
    assert record.input_tokens == result.usage.input_tokens
    assert record.output_tokens == result.usage.output_tokens


async def test_how_long_it_took_is_written_down() -> None:
    log = RecordsInMemory()
    provider = recording(FakeProvider(answers=["HIGH"], takes_seconds=0.02), log)

    await provider.generate(ASK)

    # The number is real, so this only asserts the order of magnitude: a wrong unit (seconds
    # instead of milliseconds, or nanoseconds) is what this catches.
    assert 10 <= log.records[0].latency_ms < 2_000


async def test_the_prompt_s_version_is_written_down_when_there_is_one() -> None:
    log = RecordsInMemory()
    provider = RecordedProvider(
        FakeProvider(answers=["HIGH"]), log, feature="classify", prompt_version="classify_v1"
    )

    await provider.generate(ASK)

    assert log.records[0].prompt_version == "classify_v1"


async def test_a_call_with_no_prompt_file_records_no_version() -> None:
    log = RecordsInMemory()

    await recording(FakeProvider(), log).generate(ASK)

    assert log.records[0].prompt_version is None


async def test_the_model_that_answered_is_recorded_rather_than_the_one_asked_for() -> None:
    log = RecordsInMemory()
    provider = recording(FakeProvider(answers=["ok"], chat_model="llama3.2:1b"), log)

    await provider.generate(ASK)

    assert log.records[0].model == "llama3.2:1b"


async def test_a_turn_of_the_agent_loop_is_written_down_too() -> None:
    log = RecordsInMemory()
    provider = RecordedProvider(
        FakeProvider(tool_calls=[[ToolCall(name="get_ticket")]]), log, feature="chat"
    )

    await provider.generate_with_tools(ASK, [A_TOOL])

    assert log.records[0].feature == "chat"
    assert log.records[0].success is True


async def test_an_embedding_is_recorded_as_an_embedding_whatever_asked_for_it() -> None:
    # ai.llm_calls.feature has "embed" of its own, because an embedding costs and fails
    # separately from the feature that wanted it.
    log = RecordsInMemory()
    provider = RecordedProvider(FakeProvider(), log, feature="suggest_reply")

    await provider.embed(["a chunk"])

    assert log.records[0].feature == "embed"
    assert log.records[0].model == "scripted"


async def test_a_failed_call_is_written_down_with_what_went_wrong() -> None:
    log = RecordsInMemory()
    provider = recording(FakeProvider(fails_with=LLMTransportError("Gemini answered 503")), log)

    with pytest.raises(LLMTransportError):
        await provider.generate(ASK)

    [record] = log.records
    assert record.success is False
    assert record.error == "transport"
    assert record.latency_ms >= 0


async def test_each_kind_of_failure_is_recorded_under_its_own_name() -> None:
    log = RecordsInMemory()
    for failure in (LLMTimeoutError("slow"), LLMRefusedError("no"), LLMTransportError("gone")):
        with pytest.raises(type(failure)):
            await recording(FakeProvider(fails_with=failure), log).generate(ASK)

    assert [record.error for record in log.records] == ["timeout", "refused", "transport"]


async def test_a_failure_that_is_not_the_model_s_is_written_down_as_well() -> None:
    # A bug in this service is still a call that was made and did not work. It is recorded and
    # then raised on, because it is not an answer anybody can use.
    log = RecordsInMemory()

    class Broken:
        name = "fake"
        chat_model = "scripted"
        embedding_model = "scripted"

        async def generate(self, *args: object, **kwargs: object) -> object:
            raise ZeroDivisionError("a bug in this service")

    with pytest.raises(ZeroDivisionError):
        await recording(Broken(), log).generate(ASK)

    assert log.records[0].success is False
    assert "ZeroDivisionError" in str(log.records[0].error)


async def test_a_call_that_runs_past_the_deadline_is_a_timeout() -> None:
    log = RecordsInMemory()
    provider = recording(
        FakeProvider(answers=["too late"], takes_seconds=5), log, generation_timeout=0.05
    )

    with pytest.raises(LLMTimeoutError):
        await provider.generate(ASK)

    assert log.records[0].error == "timeout"


async def test_an_embedding_has_a_deadline_of_its_own() -> None:
    # Ten seconds rather than twenty: it is a much smaller piece of work, and a feature waiting
    # on one has a person waiting behind it.
    log = RecordsInMemory()
    provider = recording(FakeProvider(takes_seconds=5), log, embedding_timeout=0.05)

    with pytest.raises(LLMTimeoutError):
        await provider.embed(["a chunk"])

    assert log.records[0].error == "timeout"


async def test_the_deadline_does_not_cut_a_call_that_answers_in_time() -> None:
    log = RecordsInMemory()
    provider = recording(FakeProvider(answers=["in time"], takes_seconds=0.01), log)

    assert (await provider.generate(ASK)).text == "in time"
    assert log.records[0].success is True


async def test_a_call_that_is_cancelled_is_not_turned_into_a_timeout() -> None:
    # A client that hangs up cancels the task. That is not the model being slow, and a service
    # that reports it as one would have a timeout for every abandoned request.
    log = RecordsInMemory()
    provider = recording(FakeProvider(answers=["never read"], takes_seconds=5), log)

    task = asyncio.create_task(provider.generate(ASK))
    await asyncio.sleep(0)
    task.cancel()

    with pytest.raises(asyncio.CancelledError):
        await task


async def test_a_failing_write_does_not_break_the_call_it_was_recording() -> None:
    # The point of the whole exercise. Observability that can take the service down is worse
    # than no observability.
    log = RefusesToWrite()
    provider = recording(FakeProvider(answers=["still an answer"]), log)

    result = await provider.generate(ASK)

    assert result.text == "still an answer"
    assert log.attempts == 1


async def test_a_failing_write_is_complained_about_in_the_log(
    caplog: pytest.LogCaptureFixture,
) -> None:
    # Swallowed silently it would be the same as not recording at all, and nobody would know.
    provider = recording(FakeProvider(answers=["still an answer"]), RefusesToWrite())

    with caplog.at_level(logging.ERROR):
        await provider.generate(ASK)

    assert any("the database is away" in record.getMessage() for record in caplog.records)


async def test_a_failing_write_does_not_hide_the_failure_it_was_recording() -> None:
    # Both things went wrong, and the one the caller is waiting on is the model's.
    provider = recording(FakeProvider(fails_with=LLMTimeoutError("slow")), RefusesToWrite())

    with pytest.raises(LLMTimeoutError):
        await provider.generate(ASK)


async def test_a_failing_write_does_not_break_an_embedding_either() -> None:
    log = RefusesToWrite()
    provider = recording(FakeProvider(), log)

    vectors = await provider.embed(["a chunk"])

    assert len(vectors[0]) == EMBEDDING_DIMENSIONS
    assert log.attempts == 1


async def test_it_still_looks_like_the_provider_it_wraps() -> None:
    # Everything above this reads the provider's name and models, and a wrapper that hid them
    # would make /v1/meta report the wrapper.
    provider = recording(FakeProvider(chat_model="a", embedding_model="b"), RecordsInMemory())

    assert provider.name == "fake"
    assert provider.chat_model == "a"
    assert provider.embedding_model == "b"


async def test_what_was_asked_still_reaches_the_provider_unchanged() -> None:
    inner = FakeProvider(answers=["HIGH"])
    provider = recording(inner, RecordsInMemory())

    await provider.generate(ASK, json_schema={"type": "object"}, temperature=0.7, max_tokens=99)

    recorded = inner.calls[0]
    assert recorded.messages == tuple(ASK)
    assert recorded.json_schema == {"type": "object"}
    assert recorded.temperature == 0.7
    assert recorded.max_tokens == 99


async def test_a_failed_call_still_says_which_provider_failed() -> None:
    # ai.llm_calls.provider has a CHECK constraint naming the three, so a row without one is
    # refused by the database - and the rows worth having most are the ones about failures.
    log = RecordsInMemory()
    provider = recording(FakeProvider(fails_with=LLMTransportError("Gemini answered 503")), log)

    with pytest.raises(LLMTransportError):
        await provider.generate(ASK)

    assert log.records[0].provider == "fake"


async def test_a_failed_call_still_says_which_model_was_asked() -> None:
    log = RecordsInMemory()
    inner = FakeProvider(fails_with=LLMTimeoutError("slow"), chat_model="gemini-3.5-flash-lite")

    with pytest.raises(LLMTimeoutError):
        await recording(inner, log).generate(ASK)

    assert log.records[0].model == "gemini-3.5-flash-lite"


async def test_a_call_log_that_hangs_does_not_hold_the_answer_back() -> None:
    # The pool waits 30 s for a connection, and the backend gives up on this service at 25 s.
    # So a database that is merely slow would throw away a good answer that arrived inside its
    # own 20 s budget - a failed write does not raise, but without a deadline of its own it
    # still breaks the call it is recording.
    class ACallLogThatNeverAnswers:
        async def write(self, record: CallRecord) -> None:
            await asyncio.sleep(3600)

    recorded = RecordedProvider(
        FakeProvider(["here it is"]), ACallLogThatNeverAnswers(), feature="summarize"
    )

    answer = await asyncio.wait_for(recorded.generate(ASK), timeout=5)

    assert answer.text == "here it is"


async def test_a_call_log_that_hangs_is_complained_about(
    caplog: pytest.LogCaptureFixture,
) -> None:
    class ACallLogThatNeverAnswers:
        async def write(self, record: CallRecord) -> None:
            await asyncio.sleep(3600)

    recorded = RecordedProvider(
        FakeProvider(["here it is"]), ACallLogThatNeverAnswers(), feature="summarize"
    )

    with caplog.at_level(logging.ERROR):
        await asyncio.wait_for(recorded.generate(ASK), timeout=5)

    assert "was not recorded" in caplog.text
