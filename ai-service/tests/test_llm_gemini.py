"""The Gemini provider: the request it builds, and what it makes of the answer.

No network. The real SDK is given an HTTP transport that answers from this file, so the request
these tests look at is the one that would have gone to Google, built by Google's own code. A
release that changes the shape of that request therefore fails here rather than in production.
"""

import json
from collections.abc import Callable
from typing import Any

import httpx2
import pytest

from app.llm.base import (
    EMBEDDING_DIMENSIONS,
    LLMRefusedError,
    LLMTimeoutError,
    LLMTransportError,
    Message,
    ToolSpec,
)
from app.llm.gemini import GeminiProvider

CHAT_MODEL = "gemini-3.5-flash-lite"
EMBED_MODEL = "gemini-embedding-2"
ASK = [Message(role="user", content="Where is my refund?")]
A_TOOL = ToolSpec(
    name="get_ticket",
    description="Read one ticket by its number",
    parameters={"type": "object", "properties": {"number": {"type": "string"}}},
)


class Wire:
    """The requests the provider made, and the answers it was given."""

    def __init__(self) -> None:
        self.requests: list[httpx2.Request] = []

    @property
    def last_body(self) -> dict[str, Any]:
        return json.loads(self.requests[-1].content)

    @property
    def last_path(self) -> str:
        return self.requests[-1].url.path


def provider_answering(
    answer: Callable[[httpx2.Request], httpx2.Response],
) -> tuple[GeminiProvider, Wire]:
    """A provider whose HTTP calls are answered by `answer` instead of by Google."""
    wire = Wire()

    def handle(request: httpx2.Request) -> httpx2.Response:
        wire.requests.append(request)
        return answer(request)

    provider = GeminiProvider(
        api_key="not-a-real-key",
        chat_model=CHAT_MODEL,
        embedding_model=EMBED_MODEL,
        transport=httpx2.MockTransport(handle),
    )
    return provider, wire


def answering(payload: dict[str, Any]) -> Callable[[httpx2.Request], httpx2.Response]:
    return lambda _: httpx2.Response(200, json=payload)


def generated(text: str, *, asked: int = 11, answered: int = 7) -> dict[str, Any]:
    """What Gemini sends back for a plain generation."""
    return {
        "candidates": [
            {"content": {"role": "model", "parts": [{"text": text}]}, "finishReason": "STOP"}
        ],
        "usageMetadata": {"promptTokenCount": asked, "candidatesTokenCount": answered},
        "modelVersion": CHAT_MODEL,
    }


def test_it_calls_itself_gemini() -> None:
    provider, _ = provider_answering(answering(generated("hello")))

    assert provider.name == "gemini"
    assert provider.chat_model == CHAT_MODEL
    assert provider.embedding_model == EMBED_MODEL


async def test_it_asks_the_model_it_was_configured_with() -> None:
    # The model is never written into the code: a task that needs a different one changes an
    # environment variable, not a release.
    provider, wire = provider_answering(answering(generated("hello")))

    await provider.generate(ASK)

    assert CHAT_MODEL in wire.last_path


async def test_it_sends_the_conversation_in_turns() -> None:
    provider, wire = provider_answering(answering(generated("hello")))

    await provider.generate(
        [
            Message(role="user", content="first"),
            Message(role="assistant", content="second"),
            Message(role="user", content="third"),
        ]
    )

    assert wire.last_body["contents"] == [
        {"role": "user", "parts": [{"text": "first"}]},
        # Gemini calls the assistant "model". Sending "assistant" is refused, so the provider
        # translates rather than passing the protocol's own word through.
        {"role": "model", "parts": [{"text": "second"}]},
        {"role": "user", "parts": [{"text": "third"}]},
    ]


async def test_a_system_message_is_sent_as_the_system_instruction() -> None:
    # Gemini keeps it apart from the conversation rather than as its first turn.
    provider, wire = provider_answering(answering(generated("hello")))

    await provider.generate(
        [Message(role="system", content="Answer briefly."), *ASK],
    )

    assert wire.last_body["systemInstruction"]["parts"] == [{"text": "Answer briefly."}]
    assert wire.last_body["contents"] == [{"role": "user", "parts": [{"text": ASK[0].content}]}]


async def test_several_system_messages_become_one_instruction() -> None:
    provider, wire = provider_answering(answering(generated("hello")))

    await provider.generate(
        [
            Message(role="system", content="Answer briefly."),
            Message(role="system", content="Be polite."),
            *ASK,
        ]
    )

    # One instruction, holding both: the protocol lets a feature add one and a prompt carry
    # another, and Gemini takes exactly one.
    assert wire.last_body["systemInstruction"]["parts"] == [
        {"text": "Answer briefly.\n\nBe polite."}
    ]


async def test_a_schema_asks_for_json_that_fits_it() -> None:
    schema = {"type": "object", "properties": {"priority": {"type": "string"}}}
    provider, wire = provider_answering(answering(generated('{"priority":"HIGH"}')))

    result = await provider.generate(ASK, json_schema=schema)

    config = wire.last_body["generationConfig"]
    assert config["responseMimeType"] == "application/json"
    assert config["responseJsonSchema"] == schema
    assert result.text == '{"priority":"HIGH"}'


async def test_without_a_schema_it_asks_for_plain_text() -> None:
    provider, wire = provider_answering(answering(generated("hello")))

    await provider.generate(ASK)

    assert "responseJsonSchema" not in wire.last_body["generationConfig"]
    assert wire.last_body["generationConfig"].get("responseMimeType") != "application/json"


async def test_the_temperature_and_the_length_limit_are_passed_on() -> None:
    provider, wire = provider_answering(answering(generated("hello")))

    await provider.generate(ASK, temperature=0.9, max_tokens=256)

    assert wire.last_body["generationConfig"]["temperature"] == 0.9
    assert wire.last_body["generationConfig"]["maxOutputTokens"] == 256


async def test_it_reports_what_the_call_cost() -> None:
    provider, _ = provider_answering(answering(generated("hello", asked=310, answered=48)))

    result = await provider.generate(ASK)

    assert result.usage.input_tokens == 310
    assert result.usage.output_tokens == 48


async def test_it_reports_the_model_that_actually_answered() -> None:
    # Gemini names the version it used, which is not always the name that was asked for.
    answer = generated("hello") | {"modelVersion": "gemini-3.5-flash-lite-001"}
    provider, _ = provider_answering(answering(answer))

    assert (await provider.generate(ASK)).model == "gemini-3.5-flash-lite-001"


async def test_an_answer_with_no_text_at_all_is_a_refusal() -> None:
    # What a safety block looks like: an answer, with nothing in it.
    blocked = {
        "candidates": [{"content": {"role": "model", "parts": []}, "finishReason": "SAFETY"}],
        "usageMetadata": {"promptTokenCount": 11},
    }
    provider, _ = provider_answering(answering(blocked))

    with pytest.raises(LLMRefusedError) as raised:
        await provider.generate(ASK)

    assert "SAFETY" in str(raised.value)


async def test_an_answer_with_no_candidate_at_all_is_a_refusal() -> None:
    provider, _ = provider_answering(answering({"promptFeedback": {"blockReason": "SAFETY"}}))

    with pytest.raises(LLMRefusedError):
        await provider.generate(ASK)


async def test_a_tool_is_offered_as_a_function_the_model_may_call() -> None:
    provider, wire = provider_answering(answering(generated("no tool needed")))

    await provider.generate_with_tools(ASK, [A_TOOL])

    [tool] = wire.last_body["tools"]
    [declared] = tool["functionDeclarations"]
    assert declared["name"] == "get_ticket"
    assert declared["description"] == A_TOOL.description
    assert declared["parameters_json_schema"] == A_TOOL.parameters


async def test_it_reads_the_tool_the_model_asked_for() -> None:
    wants_a_tool = {
        "candidates": [
            {
                "content": {
                    "role": "model",
                    "parts": [
                        {"text": "Let me look that up."},
                        {"functionCall": {"name": "get_ticket", "args": {"number": "HD-7"}}},
                    ],
                },
                "finishReason": "STOP",
            }
        ],
        "usageMetadata": {"promptTokenCount": 5, "candidatesTokenCount": 3},
    }
    provider, _ = provider_answering(answering(wants_a_tool))

    turn = await provider.generate_with_tools(ASK, [A_TOOL])

    # Both halves of the turn: a model may explain itself and ask for a tool at once.
    assert turn.text == "Let me look that up."
    assert [(call.name, call.arguments) for call in turn.tool_calls] == [
        ("get_ticket", {"number": "HD-7"})
    ]


async def test_a_turn_with_no_tool_call_is_just_an_answer() -> None:
    provider, _ = provider_answering(answering(generated("You were refunded on Tuesday.")))

    turn = await provider.generate_with_tools(ASK, [A_TOOL])

    assert turn.tool_calls == ()
    assert turn.text == "You were refunded on Tuesday."


async def test_an_answer_to_a_tool_goes_back_with_the_tool_s_name() -> None:
    provider, wire = provider_answering(answering(generated("Done.")))

    await provider.generate_with_tools(
        [*ASK, Message(role="tool", name="get_ticket", content='{"status":"OPEN"}')],
        [A_TOOL],
    )

    [part] = wire.last_body["contents"][-1]["parts"]
    assert part["functionResponse"]["name"] == "get_ticket"
    assert part["functionResponse"]["response"] == {"output": '{"status":"OPEN"}'}


async def test_an_empty_turn_is_a_refusal_rather_than_an_empty_answer() -> None:
    # An agent loop reads an empty turn as "nothing more to do", so a blocked answer that came
    # back empty would look like a finished conversation and the user would be told nothing.
    blocked = {
        "candidates": [{"content": {"role": "model", "parts": []}, "finishReason": "SAFETY"}]
    }
    provider, _ = provider_answering(answering(blocked))

    with pytest.raises(LLMRefusedError):
        await provider.generate_with_tools(ASK, [A_TOOL])


async def test_it_asks_for_embeddings_of_the_size_the_database_holds() -> None:
    provider, wire = provider_answering(
        answering({"embeddings": [{"values": [0.1] * 3072}, {"values": [0.2] * 3072}]})
    )

    await provider.embed(["first chunk", "second chunk"])

    sent = wire.last_body["requests"]
    assert [request["content"]["parts"] for request in sent] == [
        [{"text": "first chunk"}],
        [{"text": "second chunk"}],
    ]
    assert all(request["outputDimensionality"] == EMBEDDING_DIMENSIONS for request in sent)
    assert EMBED_MODEL in wire.last_path


async def test_every_text_is_embedded_on_its_own() -> None:
    # The trap this test exists for: handed a list of plain strings the SDK sends them as one
    # document with several parts, and one embedding comes back for all of them.
    provider, wire = provider_answering(
        answering({"embeddings": [{"values": [0.1] * 3072} for _ in range(3)]})
    )

    vectors = await provider.embed(["a", "b", "c"])

    assert len(wire.last_body["requests"]) == 3
    assert len(vectors) == 3


async def test_a_longer_embedding_is_cut_to_the_size_the_database_holds() -> None:
    # Belt and braces: the request asks for 768, and whatever comes back is made to fit.
    provider, _ = provider_answering(answering({"embeddings": [{"values": [0.1] * 3072}]}))

    [vector] = await provider.embed(["one chunk"])

    assert len(vector) == EMBEDDING_DIMENSIONS


async def test_an_embedding_for_a_text_that_was_not_asked_about_is_refused() -> None:
    # Vectors are matched to texts by position, so a short answer would attach one chunk's
    # embedding to another chunk.
    provider, _ = provider_answering(answering({"embeddings": [{"values": [0.1] * 768}]}))

    with pytest.raises(LLMTransportError):
        await provider.embed(["first", "second"])


async def test_an_error_from_the_service_is_a_transport_failure() -> None:
    def unavailable(_: httpx2.Request) -> httpx2.Response:
        return httpx2.Response(
            503, json={"error": {"code": 503, "status": "UNAVAILABLE", "message": "overloaded"}}
        )

    provider, _ = provider_answering(unavailable)

    with pytest.raises(LLMTransportError) as raised:
        await provider.generate(ASK)

    assert "503" in str(raised.value)


async def test_a_rejected_key_is_a_transport_failure_too() -> None:
    # Not a refusal: the model never saw the question. Asking again will not help either, but
    # the two are worth telling apart in ai.llm_calls.
    def unauthorised(_: httpx2.Request) -> httpx2.Response:
        return httpx2.Response(
            401, json={"error": {"code": 401, "status": "UNAUTHENTICATED", "message": "bad key"}}
        )

    provider, _ = provider_answering(unauthorised)

    with pytest.raises(LLMTransportError):
        await provider.generate(ASK)


async def test_a_slow_answer_is_a_timeout() -> None:
    def never_answers(request: httpx2.Request) -> httpx2.Response:
        raise httpx2.ReadTimeout("took too long", request=request)

    provider, _ = provider_answering(never_answers)

    with pytest.raises(LLMTimeoutError):
        await provider.generate(ASK)


async def test_a_connection_that_cannot_be_made_is_a_transport_failure() -> None:
    def cannot_connect(request: httpx2.Request) -> httpx2.Response:
        raise httpx2.ConnectError("no route", request=request)

    provider, _ = provider_answering(cannot_connect)

    with pytest.raises(LLMTransportError):
        await provider.generate(ASK)


async def test_an_answer_that_cannot_be_read_is_a_transport_failure() -> None:
    def nonsense(_: httpx2.Request) -> httpx2.Response:
        return httpx2.Response(200, content=b"not json at all")

    provider, _ = provider_answering(nonsense)

    with pytest.raises(LLMTransportError):
        await provider.generate(ASK)


async def test_it_gives_up_rather_than_retrying_for_minutes() -> None:
    # The SDK retries a failed call three times with a growing delay by default. The backend
    # waits 25 s in total, so a retry here is time spent on an answer nobody is still listening
    # for; this service has one attempt and one deadline.
    attempts = 0

    def unavailable(_: httpx2.Request) -> httpx2.Response:
        nonlocal attempts
        attempts += 1
        return httpx2.Response(503, json={"error": {"code": 503, "message": "overloaded"}})

    provider, _ = provider_answering(unavailable)

    with pytest.raises(LLMTransportError):
        await provider.generate(ASK)

    assert attempts == 1
