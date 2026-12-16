"""A model running on the machine, through Ollama's HTTP API.

Two endpoints are all this needs: `/api/chat`, which takes the conversation and optionally a
`format` (a JSON Schema) or `tools`, and `/api/embed`, which takes a list of texts and gives back
a list of vectors.

Ollama is here so the whole service can be developed and demonstrated with no API key, no quota
and nothing leaving the machine. It is slower and weaker than Gemini, which is why the deployment
uses Gemini; what matters is that nothing above this module can tell the difference.
"""

import json
import logging
from collections.abc import Sequence
from typing import Any

import httpx2

from app.llm.base import (
    EMBEDDING_TIMEOUT_SECONDS,
    GENERATION_TIMEOUT_SECONDS,
    GenerateResult,
    LLMRefusedError,
    LLMTimeoutError,
    LLMTransportError,
    Message,
    ToolCall,
    ToolSpec,
    ToolTurn,
    Usage,
    fit_to_dimensions,
)

logger = logging.getLogger(__name__)

CHAT_PATH = "/api/chat"
EMBED_PATH = "/api/embed"


class OllamaProvider:
    """A :class:`~app.llm.base.LLMProvider` backed by a local Ollama server.

    :param base_url: from `OLLAMA_BASE_URL`, for example `http://localhost:11434`.
    :param chat_model: from `OLLAMA_CHAT_MODEL`. It has to be installed on that server
        (`ollama pull`), which is the mistake this provider meets most often.
    :param embedding_model: from `OLLAMA_EMBED_MODEL`.
    :param transport: an HTTP transport to use instead of a real one; only the tests pass it.
    """

    name = "ollama"

    def __init__(
        self,
        *,
        base_url: str,
        chat_model: str,
        embedding_model: str,
        transport: httpx2.AsyncBaseTransport | None = None,
    ) -> None:
        self.chat_model = chat_model
        self.embedding_model = embedding_model
        self._client = httpx2.AsyncClient(
            # A trailing slash in the setting would otherwise make the path "//api/chat".
            base_url=base_url.rstrip("/"),
            # The longer of the two deadlines; each call also passes its own, and the wrapper
            # around every call holds the same ones.
            timeout=httpx2.Timeout(GENERATION_TIMEOUT_SECONDS),
            transport=transport,
        )

    async def generate(
        self,
        messages: Sequence[Message],
        *,
        json_schema: dict[str, object] | None = None,
        temperature: float = 0.2,
        max_tokens: int = 1024,
    ) -> GenerateResult:
        request: dict[str, Any] = {
            "model": self.chat_model,
            "messages": [_as_message(message) for message in messages],
            # Ollama streams by default, which arrives as a series of JSON objects. Nothing here
            # shows an answer as it is written.
            "stream": False,
            # num_predict is Ollama's name for a limit on the answer's length.
            "options": {"temperature": temperature, "num_predict": max_tokens},
        }
        if json_schema is not None:
            # `format` takes "json" or a schema. A schema is strictly better: it is the same
            # one the other provider is given, and it constrains the answer rather than only
            # its syntax.
            request["format"] = json_schema
        answer = await self._post(CHAT_PATH, request, GENERATION_TIMEOUT_SECONDS)
        message = _the_message(answer)
        text = str(message.get("content") or "").strip()
        if not text:
            raise LLMRefusedError(
                f"the model answered with no text at all ({_why_it_stopped(answer)})."
            )
        return GenerateResult(
            text=text, model=_which_model(answer, self.chat_model), usage=_cost(answer)
        )

    async def generate_with_tools(
        self,
        messages: Sequence[Message],
        tools: Sequence[ToolSpec],
        *,
        temperature: float = 0.2,
    ) -> ToolTurn:
        request = {
            "model": self.chat_model,
            "messages": [_as_message(message) for message in messages],
            "stream": False,
            "options": {"temperature": temperature},
            "tools": [
                {
                    "type": "function",
                    "function": {
                        "name": tool.name,
                        "description": tool.description,
                        "parameters": tool.parameters,
                    },
                }
                for tool in tools
            ],
        }
        answer = await self._post(CHAT_PATH, request, GENERATION_TIMEOUT_SECONDS)
        message = _the_message(answer)
        text = str(message.get("content") or "").strip()
        wanted = _tool_calls_in(message)
        if not text and not wanted:
            # An agent loop reads an empty turn as "nothing left to do", and the user would be
            # told nothing at all.
            raise LLMRefusedError(
                f"the model answered with neither words nor a tool call "
                f"({_why_it_stopped(answer)})."
            )
        return ToolTurn(
            text=text,
            tool_calls=wanted,
            model=_which_model(answer, self.chat_model),
            usage=_cost(answer),
        )

    async def embed(self, texts: Sequence[str]) -> list[list[float]]:
        if not texts:
            return []
        answer = await self._post(
            EMBED_PATH,
            {
                "model": self.embedding_model,
                "input": list(texts),
                # A ticket is written by a person and a local model's context can be small.
                # Without this, one long ticket fails the whole batch.
                "truncate": True,
            },
            EMBEDDING_TIMEOUT_SECONDS,
        )
        returned = answer.get("embeddings")
        if not isinstance(returned, list) or len(returned) != len(texts):
            # Vectors are matched to texts by position, so a short answer would file one
            # chunk's embedding under another chunk.
            raise LLMTransportError(
                f"asked Ollama for {len(texts)} embeddings and got "
                f"{len(returned) if isinstance(returned, list) else 'something else'} back"
            )
        return [fit_to_dimensions(vector) for vector in returned]

    async def _post(self, path: str, body: dict[str, Any], timeout: float) -> dict[str, Any]:
        """One request, with every way it can fail turned into an :class:`LLMError`."""
        try:
            response = await self._client.post(path, json=body, timeout=timeout)
            response.raise_for_status()
            answer = response.json()
        except httpx2.TimeoutException as error:
            raise LLMTimeoutError(
                f"Ollama did not answer in time ({type(error).__name__})."
            ) from error
        except httpx2.HTTPStatusError as error:
            # Ollama puts a sentence in "error", and it is the useful one: "model not found,
            # try pulling it first" is the mistake this provider meets most often.
            raise LLMTransportError(
                f"Ollama answered {error.response.status_code}: {_the_complaint(error.response)}"
            ) from error
        except httpx2.HTTPError as error:
            raise LLMTransportError(
                f"the call to Ollama failed ({type(error).__name__}: {error})"
            ) from error
        except ValueError as error:
            raise LLMTransportError("Ollama answered with something that is not JSON") from error
        if not isinstance(answer, dict):
            raise LLMTransportError("Ollama answered with something that is not an object")
        return answer


def _as_message(message: Message) -> dict[str, str]:
    """Ollama uses the same four roles, so only a tool's answer needs anything extra."""
    if message.role == "tool":
        return {"role": "tool", "tool_name": message.name or "", "content": message.content}
    return {"role": message.role, "content": message.content}


def _the_message(answer: dict[str, Any]) -> dict[str, Any]:
    message = answer.get("message")
    if not isinstance(message, dict):
        raise LLMTransportError("Ollama's answer holds no message")
    return message


def _tool_calls_in(message: dict[str, Any]) -> tuple[ToolCall, ...]:
    calls = message.get("tool_calls") or []
    if not isinstance(calls, list):
        raise LLMTransportError("Ollama's answer holds tool calls in a shape this cannot read")
    return tuple(_as_tool_call(call) for call in calls)


def _as_tool_call(call: object) -> ToolCall:
    function = call.get("function") if isinstance(call, dict) else None
    if not isinstance(function, dict) or not function.get("name"):
        raise LLMTransportError("Ollama asked for a tool without naming it")
    return ToolCall(name=str(function["name"]), arguments=_arguments_of(function))


def _arguments_of(function: dict[str, Any]) -> dict[str, object]:
    """The documented shape is an object; a model trained on another API sends a JSON string.

    Ollama passes whichever it got straight through, so both are read here.
    """
    arguments = function.get("arguments")
    if isinstance(arguments, str):
        try:
            arguments = json.loads(arguments)
        except ValueError as error:
            raise LLMTransportError(
                f"Ollama asked for {function['name']} with arguments that are not JSON"
            ) from error
    if arguments is None:
        return {}
    if not isinstance(arguments, dict):
        raise LLMTransportError(
            f"Ollama asked for {function['name']} with arguments that are not an object"
        )
    return arguments


def _why_it_stopped(answer: dict[str, Any]) -> str:
    reason = answer.get("done_reason")
    return f"done reason {reason}" if reason else "no reason given"


def _which_model(answer: dict[str, Any], asked_for: str) -> str:
    model = answer.get("model")
    return str(model) if model else asked_for


def _cost(answer: dict[str, Any]) -> Usage:
    """Ollama counts tokens on every answer, under names of its own."""
    return Usage(
        input_tokens=_a_count(answer.get("prompt_eval_count")),
        output_tokens=_a_count(answer.get("eval_count")),
    )


def _a_count(value: object) -> int | None:
    return value if isinstance(value, int) and value >= 0 else None


def _the_complaint(response: httpx2.Response) -> str:
    """What Ollama said went wrong, or its body if it said nothing useful."""
    try:
        body = response.json()
    except ValueError:
        return response.text.strip()[:200]
    if isinstance(body, dict) and body.get("error"):
        return str(body["error"])
    return response.text.strip()[:200]
