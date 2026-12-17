"""What a language model looks like from inside this service.

Three providers answer the same three questions - write me something, write me something and
tell me which tool to call, turn this text into numbers - and everything above this module is
written against the protocol rather than against any one of them. That is why the tests can run
the whole service against a provider that invents nothing and needs no network.

Two promises are made here rather than in each provider, because a promise each provider keeps
in its own way is not a promise:

* an embedding is always :data:`EMBEDDING_DIMENSIONS` numbers long and of unit length, whichever
  provider produced it, because the database column holds exactly that;
* every failure *of a provider* is an :class:`LLMError`, so the edge of the service has one
  thing to catch and one answer to give. A bug in this service is deliberately not dressed up as
  one: 503 says "the model is unavailable, try again", and saying that about a `TypeError` of
  my own would hide it behind an excuse.
"""

import math
from collections.abc import Sequence
from typing import Literal, Protocol, Self, runtime_checkable

from pydantic import BaseModel, ConfigDict, Field, model_validator

#: The size of the `vector` column in `ai.kb_chunks` and `ai.ticket_embeddings`. Not a setting:
#: it is a promise between the providers and the database, and a database holding vectors of one
#: size cannot be told to accept another by an environment variable.
EMBEDDING_DIMENSIONS = 768

#: How long a generation may take. The backend waits 25 s for this service, so
#: everything here has to give up first - a caller that has stopped listening is worse than a
#: refusal, because the work carries on and nothing reads the answer.
GENERATION_TIMEOUT_SECONDS = 20.0
#: The same for an embedding, which is a much smaller piece of work.
EMBEDDING_TIMEOUT_SECONDS = 10.0

#: What a call can be for. The same list is a CHECK constraint on `ai.llm_calls.feature`, so a
#: name added here without the migration to match would be refused by the database.
Feature = Literal["classify", "suggest_reply", "summarize", "chat", "embed"]

#: Who said something. "tool" is the answer of a tool the model asked for, which goes back to it
#: as part of the conversation.
Role = Literal["system", "user", "assistant", "tool"]


class LLMError(RuntimeError):
    """Anything that stopped a call from being answered.

    Every provider raises one of the three below and nothing else, so a route has one type to
    catch and one answer to give (503 `AI_UNAVAILABLE`). The `kind` is what gets recorded in
    `ai.llm_calls.error`: a word, because the column is read by somebody counting failures.
    """

    kind = "error"


class LLMTimeoutError(LLMError):
    """The provider did not answer in time."""

    kind = "timeout"


class LLMRefusedError(LLMError):
    """The provider answered, but not with the work: a safety block, or an empty answer.

    A refusal is worth telling apart from a breakdown because nothing is wrong with the service:
    asking again changes nothing, and the feature has to cope rather than retry.
    """

    kind = "refused"


class LLMTransportError(LLMError):
    """The conversation with the provider failed: no connection, an error status, or an answer
    this service cannot read.

    An unreadable answer belongs here rather than with a refusal: the model may have done its
    job perfectly, and what failed is everything around it.
    """

    kind = "transport"


class Message(BaseModel):
    """One turn of a conversation, in the one shape every provider is given."""

    model_config = ConfigDict(frozen=True)

    role: Role
    content: str
    #: Which tool answered. Only a tool's answer has one: Ollama matches an answer to the call
    #: that asked for it by this name.
    name: str | None = None

    @model_validator(mode="after")
    def _only_a_tool_is_named(self) -> Self:
        if self.name is not None and self.role != "tool":
            raise ValueError("only a tool's answer carries a name")
        return self


class ToolSpec(BaseModel):
    """A tool offered to the model: what it is called, what it does, what it takes."""

    model_config = ConfigDict(frozen=True)

    name: str = Field(min_length=1)
    description: str = Field(min_length=1)
    #: JSON Schema for an object. Both providers take JSON Schema, so it is passed through
    #: unchanged rather than described twice.
    parameters: dict[str, object]


class ToolCall(BaseModel):
    """The model asking for a tool to be run, with the arguments it chose."""

    model_config = ConfigDict(frozen=True)

    name: str
    arguments: dict[str, object] = Field(default_factory=dict)


class Usage(BaseModel):
    """What the provider says the call cost. Either number may be missing: a provider that does
    not count is normal, and a guess would be worse than a gap in `ai.llm_calls`."""

    model_config = ConfigDict(frozen=True)

    input_tokens: int | None = Field(default=None, ge=0)
    output_tokens: int | None = Field(default=None, ge=0)


class GenerateResult(BaseModel):
    """An answer in words."""

    model_config = ConfigDict(frozen=True)

    text: str
    #: Which model actually answered, as the provider named it. Recorded as it is: when the
    #: answers change and nothing else did, this is the first question.
    model: str
    usage: Usage = Usage()


class ToolTurn(BaseModel):
    """One turn of an agent loop: what the model said, and what it wants run.

    Both can be filled at once - a model may explain itself and ask for a tool in the same turn -
    and both can be empty, which the loop reads as "nothing more to do".
    """

    model_config = ConfigDict(frozen=True)

    text: str = ""
    tool_calls: tuple[ToolCall, ...] = ()
    model: str
    usage: Usage = Usage()


@runtime_checkable
class LLMProvider(Protocol):
    """What the rest of the service may ask a language model to do.

    A protocol and not a base class: a class is a provider because it has these methods, not
    because of what it inherits. So the fake provider the tests use never imports an SDK, and a
    test run never has a way to reach the network.
    """

    #: `gemini`, `ollama` or `fake`. Goes into `ai.llm_calls.provider`, which has a CHECK
    #: constraint listing exactly those three.
    name: str
    #: The models this provider was configured with, reported by `GET /v1/meta`.
    chat_model: str
    embedding_model: str

    async def generate(
        self,
        messages: Sequence[Message],
        *,
        json_schema: dict[str, object] | None = None,
        temperature: float = 0.2,
        max_tokens: int = 1024,
    ) -> GenerateResult:
        """Answer in words, or - with a schema - in JSON that fits it."""
        ...

    async def generate_with_tools(
        self,
        messages: Sequence[Message],
        tools: Sequence[ToolSpec],
        *,
        temperature: float = 0.2,
    ) -> ToolTurn:
        """Answer, or ask for one of the tools to be run."""
        ...

    async def embed(self, texts: Sequence[str]) -> list[list[float]]:
        """Turn each text into :data:`EMBEDDING_DIMENSIONS` numbers of unit length."""
        ...


def fit_to_dimensions(vector: Sequence[float]) -> list[float]:
    """Make one provider's vector fit the column every provider's vectors share.

    Too long is cut down: Gemini answers with 3072 numbers unless asked otherwise, and both of
    its embedding models are built so that the first 768 are a usable embedding by themselves.
    Too short is refused instead of padded, because padding produces a vector of the right
    length that means something else, and 768 numbers that are not an embedding are worse than
    no embedding at all.

    The result is always of unit length, so that cosine distance in the database compares two
    embeddings on the same scale whichever provider made them.

    What is in the list is checked, not assumed. Ollama's answer is plain JSON, so a model or a
    version that puts a string or a null among the numbers would otherwise reach the arithmetic
    below and come out as a `TypeError` - a 500 with a stack trace, when every failure of a
    provider is supposed to reach the caller as one `LLMError` and a 503.

    :raises LLMError: the answer is not a list of numbers, is too short, or is nothing but zeros.
    """
    if not isinstance(vector, Sequence) or isinstance(vector, str | bytes):
        raise LLMTransportError(
            f"the provider returned {type(vector).__name__} where an embedding was expected"
        )
    if not all(isinstance(value, int | float) and not isinstance(value, bool) for value in vector):
        raise LLMTransportError("the provider returned an embedding holding something not a number")
    if len(vector) < EMBEDDING_DIMENSIONS:
        raise LLMTransportError(
            f"the provider returned an embedding of {len(vector)} numbers, "
            f"and this service stores {EMBEDDING_DIMENSIONS}"
        )
    cut = list(vector[:EMBEDDING_DIMENSIONS])
    length = math.sqrt(sum(value * value for value in cut))
    if length == 0.0:
        raise LLMTransportError("the provider returned an embedding of nothing but zeros")
    return [value / length for value in cut]
