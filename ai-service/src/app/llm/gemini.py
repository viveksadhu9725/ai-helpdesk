"""Gemini, through Google's own `google-genai` SDK.

The SDK is given the request and asked to send it; this module's job is the translation on both
sides - the protocol's messages into Gemini's idea of a conversation, and Gemini's answer back
into a :class:`~app.llm.base.GenerateResult` or a :class:`~app.llm.base.ToolTurn`.

Three things here are deliberate and were learnt from the SDK rather than from its documentation:

* a list of plain strings handed to `embed_content` is sent as **one** document with several
  parts, and one embedding comes back for all of them. Each text is therefore wrapped in a
  `Content` of its own.
* reading `.text` off an answer that also holds a function call emits a warning. The parts are
  read directly, which is clearer anyway: a turn can hold words and a tool call at once.
* the SDK retries a failed call three times with a growing delay. This service asks once. The
  backend waits 25 s for an answer, so a retry is time spent on something nobody is listening
  for any more.
"""

import json
from collections.abc import Sequence

import httpx2
from google import genai
from google.genai import errors, types

from app.llm.base import (
    EMBEDDING_DIMENSIONS,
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

#: Gemini's word for the assistant.
MODEL_ROLE = "model"

#: What the embeddings are for. Both the knowledge base and the ticket index store documents and
#: search them by a short query, which is what this task type is built for.
EMBEDDING_TASK = "RETRIEVAL_DOCUMENT"


class GeminiProvider:
    """A :class:`~app.llm.base.LLMProvider` backed by the Gemini API.

    :param api_key: from `GEMINI_API_KEY`. Never logged, and never part of an error.
    :param chat_model: from `GEMINI_CHAT_MODEL`. No model name is written into this code: which
        models are free changes, and a change of model should be a change of environment.
    :param embedding_model: from `GEMINI_EMBED_MODEL`.
    :param transport: an HTTP transport to use instead of a real one. Only the tests pass this,
        and it is what lets them check the request Google's own code builds without sending it.
    """

    name = "gemini"

    def __init__(
        self,
        *,
        api_key: str,
        chat_model: str,
        embedding_model: str,
        transport: httpx2.AsyncBaseTransport | None = None,
    ) -> None:
        self.chat_model = chat_model
        self.embedding_model = embedding_model
        self._client = genai.Client(
            api_key=api_key,
            http_options=types.HttpOptions(
                # Milliseconds, checked against the SDK's own field description. The wrapper
                # around every call has the same deadline; this one is what actually closes the
                # socket, so the work stops instead of carrying on unread.
                timeout=int(GENERATION_TIMEOUT_SECONDS * 1000),
                retry_options=types.HttpRetryOptions(attempts=1),
                httpx_async_client=httpx2.AsyncClient(transport=transport)
                if transport is not None
                else None,
            ),
        )

    async def generate(
        self,
        messages: Sequence[Message],
        *,
        json_schema: dict[str, object] | None = None,
        temperature: float = 0.2,
        max_tokens: int = 1024,
    ) -> GenerateResult:
        instruction, conversation = _split_off_the_system_instruction(messages)
        config = types.GenerateContentConfig(
            system_instruction=instruction,
            temperature=temperature,
            max_output_tokens=max_tokens,
            # Both are required together: a schema without the mime type is ignored, and the
            # SDK refuses a JSON Schema alongside its own `response_schema`.
            response_mime_type="application/json" if json_schema else None,
            response_json_schema=json_schema,
        )
        answer = await self._ask(conversation, config)
        text, _ = _read_the_parts(answer)
        if not text:
            raise LLMRefusedError(
                f"Gemini answered with no text at all ({_why_it_stopped(answer)})."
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
        instruction, conversation = _split_off_the_system_instruction(messages)
        config = types.GenerateContentConfig(
            system_instruction=instruction,
            temperature=temperature,
            tools=[
                types.Tool(
                    function_declarations=[
                        types.FunctionDeclaration(
                            name=tool.name,
                            description=tool.description,
                            # JSON Schema as given. The SDK's own Schema type would mean
                            # describing every tool twice, once here and once for Ollama.
                            parameters_json_schema=tool.parameters,
                        )
                        for tool in tools
                    ]
                )
            ],
        )
        answer = await self._ask(conversation, config)
        text, wanted = _read_the_parts(answer)
        if not text and not wanted:
            # An agent loop reads an empty turn as "nothing left to do", so a blocked answer
            # that came back empty would end the conversation and tell the user nothing.
            raise LLMRefusedError(
                f"Gemini answered with neither words nor a tool call ({_why_it_stopped(answer)})."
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
        try:
            answer = await self._client.aio.models.embed_content(
                model=self.embedding_model,
                # One Content per text. A list of plain strings is sent as a single document
                # with several parts, and a single embedding comes back for all of them.
                contents=[
                    types.Content(role="user", parts=[types.Part(text=text)]) for text in texts
                ],
                config=types.EmbedContentConfig(
                    output_dimensionality=EMBEDDING_DIMENSIONS,
                    task_type=EMBEDDING_TASK,
                ),
            )
        except Exception as error:
            raise _as_llm_error(error) from error
        returned = list(answer.embeddings or [])
        if len(returned) != len(texts):
            # Vectors are matched to texts by position, so a short answer would file one
            # chunk's embedding under another chunk.
            raise LLMTransportError(
                f"asked Gemini for {len(texts)} embeddings and got {len(returned)} back"
            )
        return [fit_to_dimensions(embedding.values or []) for embedding in returned]

    async def _ask(
        self, conversation: list[types.Content], config: types.GenerateContentConfig
    ) -> types.GenerateContentResponse:
        try:
            return await self._client.aio.models.generate_content(
                model=self.chat_model, contents=conversation, config=config
            )
        except Exception as error:
            raise _as_llm_error(error) from error


def _split_off_the_system_instruction(
    messages: Sequence[Message],
) -> tuple[str | None, list[types.Content]]:
    """Gemini keeps the system instruction apart from the conversation, not as its first turn.

    Several system messages become one instruction, because the protocol allows a feature to add
    one and a prompt to carry another, and Gemini takes exactly one.
    """
    instructions = [message.content for message in messages if message.role == "system"]
    conversation = [_as_content(message) for message in messages if message.role != "system"]
    return ("\n\n".join(instructions) or None, conversation)


def _as_content(message: Message) -> types.Content:
    if message.role == "tool":
        return types.Content(
            role="user",
            parts=[
                types.Part.from_function_response(
                    name=message.name or "",
                    # The API wants an object, and a tool here answers with text. "output" is
                    # the name the SDK's own examples use for exactly this.
                    response={"output": message.content},
                )
            ],
        )
    role = MODEL_ROLE if message.role == "assistant" else "user"
    return types.Content(role=role, parts=[types.Part(text=message.content)])


def _read_the_parts(
    answer: types.GenerateContentResponse,
) -> tuple[str, tuple[ToolCall, ...]]:
    """What the model said and what it wants run, read off the parts rather than off `.text`.

    `.text` warns when the answer also holds a function call, and this project turns warnings
    into errors. Reading the parts is what the warning asks for anyway.
    """
    candidates = answer.candidates or []
    if not candidates:
        return "", ()
    parts = (candidates[0].content.parts if candidates[0].content else None) or []
    said = [part.text for part in parts if part.text]
    wanted = tuple(
        ToolCall(name=part.function_call.name or "", arguments=part.function_call.args or {})
        for part in parts
        if part.function_call
    )
    return "".join(said).strip(), wanted


def _why_it_stopped(answer: types.GenerateContentResponse) -> str:
    """A short reason for an empty answer, for the message of a refusal."""
    candidates = answer.candidates or []
    if candidates and candidates[0].finish_reason:
        return f"finish reason {candidates[0].finish_reason.value}"
    if answer.prompt_feedback and answer.prompt_feedback.block_reason:
        return f"the prompt was blocked: {answer.prompt_feedback.block_reason.value}"
    return "no reason given"


def _which_model(answer: types.GenerateContentResponse, asked_for: str) -> str:
    """The version that answered, which is not always the name that was asked for."""
    return answer.model_version or asked_for


def _cost(answer: types.GenerateContentResponse) -> Usage:
    usage = answer.usage_metadata
    if usage is None:
        return Usage()
    return Usage(input_tokens=usage.prompt_token_count, output_tokens=usage.candidates_token_count)


def _as_llm_error(error: Exception) -> Exception:
    """Everything the SDK can raise, sorted into the three failures this service knows.

    A timeout is its own kind because it is the one the deployment will actually meet. An error
    status is a transport failure and not a refusal: the model never saw the question, so there
    is nothing for a feature to cope with - the service is simply not working.

    Anything else is returned unchanged, and so becomes a 500 rather than a 503. That is on
    purpose: a failure this function does not recognise is not a provider being unavailable, it
    is something I did not foresee, and 503 would tell the caller to try again for a bug that
    retrying cannot fix.
    """
    if isinstance(error, httpx2.TimeoutException):
        return LLMTimeoutError(f"Gemini did not answer in time ({type(error).__name__}).")
    if isinstance(error, errors.APIError):
        # The message comes from Google and names neither the key nor the prompt; checked on a
        # real 401 and a real 503.
        return LLMTransportError(f"Gemini answered {error.code}: {error.message}")
    if isinstance(error, httpx2.HTTPError | json.JSONDecodeError | ValueError):
        return LLMTransportError(f"the call to Gemini failed ({type(error).__name__}: {error})")
    return error
