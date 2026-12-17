"""The provider the tests use: it invents nothing and reaches nothing."""

import pytest

from app.llm.base import (
    EMBEDDING_DIMENSIONS,
    LLMRefusedError,
    LLMTimeoutError,
    Message,
    ToolCall,
    ToolSpec,
)
from app.llm.fake import FakeProvider

ASK = [Message(role="user", content="Where is my refund?")]
A_TOOL = ToolSpec(
    name="get_ticket",
    description="Read one ticket",
    parameters={"type": "object", "properties": {"number": {"type": "string"}}},
)


def test_it_calls_itself_fake() -> None:
    # The name is written to ai.llm_calls.provider, whose CHECK constraint lists it.
    assert FakeProvider().name == "fake"


async def test_it_answers_with_the_next_scripted_answer() -> None:
    provider = FakeProvider(answers=["first", "second"])

    assert (await provider.generate(ASK)).text == "first"
    assert (await provider.generate(ASK)).text == "second"


async def test_it_answers_the_same_thing_twice_when_the_script_is_one_answer_long() -> None:
    # A test that does not care what comes back should not have to count the calls.
    provider = FakeProvider(answers=["only"])

    assert (await provider.generate(ASK)).text == "only"
    assert (await provider.generate(ASK)).text == "only"


async def test_it_remembers_what_it_was_asked() -> None:
    # This is how a test asserts on the prompt a feature built, which is the thing worth testing
    # about a feature that calls a model.
    provider = FakeProvider(answers=["ok"])

    await provider.generate(ASK, json_schema={"type": "object"}, temperature=0.7, max_tokens=99)

    recorded = provider.calls[0]
    assert recorded.messages == tuple(ASK)
    assert recorded.json_schema == {"type": "object"}
    assert recorded.temperature == 0.7
    assert recorded.max_tokens == 99


async def test_it_asks_for_the_scripted_tool() -> None:
    wanted = ToolCall(name="get_ticket", arguments={"number": "HD-7"})
    provider = FakeProvider(tool_calls=[[wanted]])

    turn = await provider.generate_with_tools(ASK, [A_TOOL])

    assert turn.tool_calls == (wanted,)


async def test_it_stops_asking_for_tools_once_the_script_runs_out() -> None:
    # An agent loop that is fed tool calls for ever never ends. The last turn has to be an
    # answer, which is what the real thing does too.
    provider = FakeProvider(answers=["here it is"], tool_calls=[[ToolCall(name="get_ticket")]])

    first = await provider.generate_with_tools(ASK, [A_TOOL])
    second = await provider.generate_with_tools(ASK, [A_TOOL])

    assert len(first.tool_calls) == 1
    assert second.tool_calls == ()
    assert second.text == "here it is"


async def test_it_remembers_which_tools_it_was_offered() -> None:
    provider = FakeProvider()

    await provider.generate_with_tools(ASK, [A_TOOL])

    assert provider.calls[0].tools == (A_TOOL,)


async def test_every_embedding_is_the_size_the_database_holds() -> None:
    vectors = await FakeProvider().embed(["one", "two"])

    assert len(vectors) == 2
    assert all(len(vector) == EMBEDDING_DIMENSIONS for vector in vectors)


async def test_the_same_text_always_gives_the_same_embedding() -> None:
    # Derived from a hash of the text, so a test can assert that two tickets are alike without
    # a model and without a fixture file of 768 numbers.
    provider = FakeProvider()

    first = await provider.embed(["a refund question"])
    second = await provider.embed(["a refund question"])

    assert first == second


async def test_different_texts_give_different_embeddings() -> None:
    provider = FakeProvider()

    [refund], [hostel] = await provider.embed(["refund"]), await provider.embed(["hostel"])

    assert refund != hostel


async def test_it_can_be_told_to_fail() -> None:
    # How a test covers the unhappy path of a feature without waiting 20 s for a real timeout.
    provider = FakeProvider(fails_with=LLMTimeoutError("the model took too long"))

    with pytest.raises(LLMTimeoutError):
        await provider.generate(ASK)
    with pytest.raises(LLMTimeoutError):
        await provider.generate_with_tools(ASK, [A_TOOL])
    with pytest.raises(LLMTimeoutError):
        await provider.embed(["anything"])


async def test_a_failure_is_raised_every_time_and_not_only_once() -> None:
    provider = FakeProvider(fails_with=LLMRefusedError("not answering that"))

    for _ in range(2):
        with pytest.raises(LLMRefusedError):
            await provider.generate(ASK)


async def test_it_can_be_told_to_be_slow() -> None:
    # So that a test of the service's own deadline has something to run out against. Short
    # enough that this test does not wait for it; the deadline test sets its own deadline lower.
    provider = FakeProvider(answers=["eventually"], takes_seconds=0.05)

    result = await provider.generate(ASK)

    assert result.text == "eventually"


async def test_its_embeddings_are_unit_vectors_like_every_other_provider_s() -> None:
    # The fake is what the tests run against, so if it alone broke the promise base.py makes,
    # the tests would be proving something about a provider the deployment never uses.
    import math

    [vector] = await FakeProvider().embed(["a refund question"])

    assert math.isclose(math.sqrt(sum(value * value for value in vector)), 1.0, abs_tol=1e-9)
