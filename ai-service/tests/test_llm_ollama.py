"""The Ollama provider: the HTTP request it sends, and what it makes of the answer.

No network and no Ollama. The provider's HTTP client is given a transport that answers from this
file, so these tests check the body that would have gone to `/api/chat` and `/api/embed`.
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
from app.llm.ollama import OllamaProvider

BASE_URL = "http://ollama.invalid:11434"
CHAT_MODEL = "llama3.2:3b"
EMBED_MODEL = "nomic-embed-text"
ASK = [Message(role="user", content="Where is my refund?")]
A_TOOL = ToolSpec(
    name="get_ticket",
    description="Read one ticket by its number",
    parameters={"type": "object", "properties": {"number": {"type": "string"}}},
)


class Wire:
    def __init__(self) -> None:
        self.requests: list[httpx2.Request] = []

    @property
    def last_body(self) -> dict[str, Any]:
        return json.loads(self.requests[-1].content)

    @property
    def last_url(self) -> str:
        return str(self.requests[-1].url)


def provider_answering(
    answer: Callable[[httpx2.Request], httpx2.Response],
) -> tuple[OllamaProvider, Wire]:
    wire = Wire()

    def handle(request: httpx2.Request) -> httpx2.Response:
        wire.requests.append(request)
        return answer(request)

    provider = OllamaProvider(
        base_url=BASE_URL,
        chat_model=CHAT_MODEL,
        embedding_model=EMBED_MODEL,
        transport=httpx2.MockTransport(handle),
    )
    return provider, wire


def answering(payload: dict[str, Any]) -> Callable[[httpx2.Request], httpx2.Response]:
    return lambda _: httpx2.Response(200, json=payload)


def said(text: str, *, asked: int = 11, answered: int = 7) -> dict[str, Any]:
    return {
        "model": CHAT_MODEL,
        "created_at": "2026-12-17T09:00:00.000000Z",
        "message": {"role": "assistant", "content": text},
        "done": True,
        "done_reason": "stop",
        "prompt_eval_count": asked,
        "eval_count": answered,
    }


def test_it_calls_itself_ollama() -> None:
    provider, _ = provider_answering(answering(said("hello")))

    assert provider.name == "ollama"
    assert provider.chat_model == CHAT_MODEL
    assert provider.embedding_model == EMBED_MODEL


async def test_it_asks_the_chat_endpoint_of_the_server_it_was_given() -> None:
    provider, wire = provider_answering(answering(said("hello")))

    await provider.generate(ASK)

    assert wire.last_url == f"{BASE_URL}/api/chat"
    assert wire.last_body["model"] == CHAT_MODEL


async def test_it_asks_for_the_whole_answer_at_once() -> None:
    # Ollama streams by default, which would arrive as a series of JSON objects. Nothing here
    # shows a reply as it is written, so the whole answer in one response is simpler and right.
    provider, wire = provider_answering(answering(said("hello")))

    await provider.generate(ASK)

    assert wire.last_body["stream"] is False


async def test_it_sends_the_conversation_as_it_is() -> None:
    # Ollama uses the same four roles this service does, so nothing is translated.
    provider, wire = provider_answering(answering(said("hello")))

    await provider.generate(
        [
            Message(role="system", content="Answer briefly."),
            Message(role="user", content="first"),
            Message(role="assistant", content="second"),
        ]
    )

    assert wire.last_body["messages"] == [
        {"role": "system", "content": "Answer briefly."},
        {"role": "user", "content": "first"},
        {"role": "assistant", "content": "second"},
    ]


async def test_an_answer_from_a_tool_carries_the_tool_s_name() -> None:
    # How Ollama matches an answer to the call that asked for it.
    provider, wire = provider_answering(answering(said("Done.")))

    await provider.generate([Message(role="tool", name="get_ticket", content='{"status":"OPEN"}')])

    assert wire.last_body["messages"] == [
        {"role": "tool", "tool_name": "get_ticket", "content": '{"status":"OPEN"}'}
    ]


async def test_a_schema_is_sent_as_the_format_of_the_answer() -> None:
    schema = {"type": "object", "properties": {"priority": {"type": "string"}}}
    provider, wire = provider_answering(answering(said('{"priority":"HIGH"}')))

    result = await provider.generate(ASK, json_schema=schema)

    assert wire.last_body["format"] == schema
    assert result.text == '{"priority":"HIGH"}'


async def test_without_a_schema_no_format_is_asked_for() -> None:
    provider, wire = provider_answering(answering(said("hello")))

    await provider.generate(ASK)

    assert "format" not in wire.last_body


async def test_the_temperature_and_the_length_limit_are_sent_as_options() -> None:
    # Ollama calls the limit num_predict and takes both inside "options", not beside the model.
    provider, wire = provider_answering(answering(said("hello")))

    await provider.generate(ASK, temperature=0.9, max_tokens=256)

    assert wire.last_body["options"] == {"temperature": 0.9, "num_predict": 256}


async def test_it_reports_what_the_call_cost() -> None:
    provider, _ = provider_answering(answering(said("hello", asked=310, answered=48)))

    result = await provider.generate(ASK)

    assert result.usage.input_tokens == 310
    assert result.usage.output_tokens == 48


async def test_it_reports_the_model_that_answered() -> None:
    provider, _ = provider_answering(answering(said("hello") | {"model": "llama3.2:1b"}))

    assert (await provider.generate(ASK)).model == "llama3.2:1b"


async def test_an_empty_answer_is_a_refusal() -> None:
    provider, _ = provider_answering(answering(said("")))

    with pytest.raises(LLMRefusedError):
        await provider.generate(ASK)


async def test_a_tool_is_offered_as_a_function() -> None:
    provider, wire = provider_answering(answering(said("no tool needed")))

    await provider.generate_with_tools(ASK, [A_TOOL])

    assert wire.last_body["tools"] == [
        {
            "type": "function",
            "function": {
                "name": "get_ticket",
                "description": A_TOOL.description,
                "parameters": A_TOOL.parameters,
            },
        }
    ]


async def test_it_reads_the_tool_the_model_asked_for() -> None:
    wants_a_tool = said("") | {
        "message": {
            "role": "assistant",
            "content": "Let me look that up.",
            "tool_calls": [
                {
                    "type": "function",
                    "function": {"name": "get_ticket", "arguments": {"number": "HD-7"}},
                }
            ],
        }
    }
    provider, _ = provider_answering(answering(wants_a_tool))

    turn = await provider.generate_with_tools(ASK, [A_TOOL])

    assert turn.text == "Let me look that up."
    assert [(call.name, call.arguments) for call in turn.tool_calls] == [
        ("get_ticket", {"number": "HD-7"})
    ]


async def test_arguments_that_arrive_as_text_are_read_as_well() -> None:
    # The documented shape is an object, but a model that was trained on the OpenAI API sends a
    # JSON string instead, and Ollama passes it through.
    as_text = said("") | {
        "message": {
            "role": "assistant",
            "content": "",
            "tool_calls": [{"function": {"name": "get_ticket", "arguments": '{"number": "HD-7"}'}}],
        }
    }
    provider, _ = provider_answering(answering(as_text))

    turn = await provider.generate_with_tools(ASK, [A_TOOL])

    assert turn.tool_calls[0].arguments == {"number": "HD-7"}


async def test_a_turn_with_no_tool_call_is_just_an_answer() -> None:
    provider, _ = provider_answering(answering(said("You were refunded on Tuesday.")))

    turn = await provider.generate_with_tools(ASK, [A_TOOL])

    assert turn.tool_calls == ()
    assert turn.text == "You were refunded on Tuesday."


async def test_a_turn_with_neither_words_nor_a_tool_call_is_a_refusal() -> None:
    provider, _ = provider_answering(answering(said("")))

    with pytest.raises(LLMRefusedError):
        await provider.generate_with_tools(ASK, [A_TOOL])


async def test_it_embeds_every_text_in_one_request() -> None:
    # /api/embed takes a list, which is one round trip for a whole document's chunks.
    provider, wire = provider_answering(
        answering({"model": EMBED_MODEL, "embeddings": [[0.1] * 768, [0.2] * 768]})
    )

    vectors = await provider.embed(["first chunk", "second chunk"])

    assert wire.last_url == f"{BASE_URL}/api/embed"
    assert wire.last_body["model"] == EMBED_MODEL
    assert wire.last_body["input"] == ["first chunk", "second chunk"]
    assert len(vectors) == 2
    assert all(len(vector) == EMBEDDING_DIMENSIONS for vector in vectors)


async def test_a_text_too_long_for_the_model_is_shortened_rather_than_refused() -> None:
    # A knowledge-base chunk is sized by this service, but a ticket is written by a person and
    # a local model's context can be small. Half an embedding of a long ticket beats none.
    provider, wire = provider_answering(answering({"embeddings": [[0.1] * 768]}))

    await provider.embed(["a very long ticket"])

    assert wire.last_body["truncate"] is True


async def test_a_longer_embedding_is_cut_to_the_size_the_database_holds() -> None:
    provider, _ = provider_answering(answering({"embeddings": [[0.1] * 1024]}))

    [vector] = await provider.embed(["one chunk"])

    assert len(vector) == EMBEDDING_DIMENSIONS


async def test_an_embedding_for_a_text_that_was_not_asked_about_is_refused() -> None:
    provider, _ = provider_answering(answering({"embeddings": [[0.1] * 768]}))

    with pytest.raises(LLMTransportError):
        await provider.embed(["first", "second"])


async def test_nothing_is_asked_for_when_there_is_nothing_to_embed() -> None:
    provider, wire = provider_answering(answering({"embeddings": []}))

    assert await provider.embed([]) == []
    assert wire.requests == []


async def test_a_model_that_is_not_installed_is_a_transport_failure() -> None:
    # The likely mistake with Ollama: the server is running and the model was never pulled.
    def not_found(_: httpx2.Request) -> httpx2.Response:
        return httpx2.Response(
            404, json={"error": f'model "{CHAT_MODEL}" not found, try pulling it'}
        )

    provider, _ = provider_answering(not_found)

    with pytest.raises(LLMTransportError) as raised:
        await provider.generate(ASK)

    assert "404" in str(raised.value)
    assert "pulling" in str(raised.value)


async def test_a_server_that_is_not_running_is_a_transport_failure() -> None:
    def cannot_connect(request: httpx2.Request) -> httpx2.Response:
        raise httpx2.ConnectError("connection refused", request=request)

    provider, _ = provider_answering(cannot_connect)

    with pytest.raises(LLMTransportError):
        await provider.generate(ASK)


async def test_a_slow_answer_is_a_timeout() -> None:
    def never_answers(request: httpx2.Request) -> httpx2.Response:
        raise httpx2.ReadTimeout("took too long", request=request)

    provider, _ = provider_answering(never_answers)

    with pytest.raises(LLMTimeoutError):
        await provider.generate(ASK)


async def test_an_answer_that_is_not_json_is_a_transport_failure() -> None:
    def nonsense(_: httpx2.Request) -> httpx2.Response:
        return httpx2.Response(200, content=b"not json at all")

    provider, _ = provider_answering(nonsense)

    with pytest.raises(LLMTransportError):
        await provider.generate(ASK)


async def test_an_answer_missing_the_message_is_a_transport_failure() -> None:
    provider, _ = provider_answering(answering({"model": CHAT_MODEL, "done": True}))

    with pytest.raises(LLMTransportError):
        await provider.generate(ASK)


async def test_the_server_address_may_be_written_with_a_trailing_slash() -> None:
    # It is a URL somebody types into .env, and "http://localhost:11434/" is the same server.
    wire = Wire()

    def handle(request: httpx2.Request) -> httpx2.Response:
        wire.requests.append(request)
        return httpx2.Response(200, json=said("hello"))

    provider = OllamaProvider(
        base_url=f"{BASE_URL}/",
        chat_model=CHAT_MODEL,
        embedding_model=EMBED_MODEL,
        transport=httpx2.MockTransport(handle),
    )

    await provider.generate(ASK)

    assert wire.last_url == f"{BASE_URL}/api/chat"
