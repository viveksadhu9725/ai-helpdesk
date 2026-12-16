"""A provider that invents nothing, reaches nothing, and answers the same way every time.

This is what the whole test suite runs against. It exists so that a test of a feature - the
classifier, the assistant's agent loop - is a test of that feature and not of a model's mood: the
answers are written by the test, so the test can assert on what the feature did with them.

It also records what it was asked. That is usually the interesting half: the thing worth checking
about a feature that calls a model is the prompt it built and the tools it offered.
"""

import asyncio
import hashlib
import struct
from collections.abc import Sequence

from pydantic import BaseModel, ConfigDict

from app.llm.base import (
    EMBEDDING_DIMENSIONS,
    GenerateResult,
    LLMError,
    Message,
    ToolCall,
    ToolSpec,
    ToolTurn,
    Usage,
    fit_to_dimensions,
)

#: What the fake provider calls its model. It is written to `ai.llm_calls.model` like any other,
#: so a row from a test or a demo is recognisable for what it is.
MODEL = "scripted"

#: What it answers when the test did not care enough to script anything.
DEFAULT_ANSWER = "A scripted answer from the fake provider."


class RecordedCall(BaseModel):
    """One call, kept so that a test can look at what the service asked for."""

    model_config = ConfigDict(frozen=True)

    messages: tuple[Message, ...]
    tools: tuple[ToolSpec, ...] = ()
    json_schema: dict[str, object] | None = None
    temperature: float | None = None
    max_tokens: int | None = None
    texts: tuple[str, ...] = ()


class FakeProvider:
    """A scripted :class:`~app.llm.base.LLMProvider`.

    :param answers: answers to `generate`, in order. The last one is repeated once the script
        runs out, so a test that does not care what comes back need not count the calls.
    :param tool_calls: one list of tool calls per turn of `generate_with_tools`, in order. Once
        they run out it answers in words instead, which is what ends an agent loop - a provider
        that asks for a tool for ever is a loop that never ends.
    :param fails_with: raised by every method instead of answering. How a test covers a failing
        model without waiting for a real one to fail.
    :param takes_seconds: how long each call pretends to take, for a test of a deadline.
    """

    name = "fake"

    def __init__(
        self,
        answers: Sequence[str] | None = None,
        tool_calls: Sequence[Sequence[ToolCall]] | None = None,
        *,
        fails_with: LLMError | None = None,
        takes_seconds: float = 0.0,
        chat_model: str = MODEL,
        embedding_model: str = MODEL,
    ) -> None:
        self._answers = list(answers) if answers else [DEFAULT_ANSWER]
        self._tool_calls = [tuple(turn) for turn in (tool_calls or ())]
        self._fails_with = fails_with
        self._takes_seconds = takes_seconds
        self.chat_model = chat_model
        self.embedding_model = embedding_model
        #: Every call made so far, in order.
        self.calls: list[RecordedCall] = []
        self._generated = 0
        self._turns = 0

    async def generate(
        self,
        messages: Sequence[Message],
        *,
        json_schema: dict[str, object] | None = None,
        temperature: float = 0.2,
        max_tokens: int = 1024,
    ) -> GenerateResult:
        self.calls.append(
            RecordedCall(
                messages=tuple(messages),
                json_schema=json_schema,
                temperature=temperature,
                max_tokens=max_tokens,
            )
        )
        await self._pretend_to_work()
        return GenerateResult(
            text=self._next_answer(), model=self.chat_model, usage=self._usage(messages)
        )

    async def generate_with_tools(
        self,
        messages: Sequence[Message],
        tools: Sequence[ToolSpec],
        *,
        temperature: float = 0.2,
    ) -> ToolTurn:
        self.calls.append(
            RecordedCall(messages=tuple(messages), tools=tuple(tools), temperature=temperature)
        )
        await self._pretend_to_work()
        wanted = self._next_tool_calls()
        return ToolTurn(
            text="" if wanted else self._next_answer(),
            tool_calls=wanted,
            model=self.chat_model,
            usage=self._usage(messages),
        )

    async def embed(self, texts: Sequence[str]) -> list[list[float]]:
        self.calls.append(RecordedCall(messages=(), texts=tuple(texts)))
        await self._pretend_to_work()
        return [embedding_of(text) for text in texts]

    async def _pretend_to_work(self) -> None:
        if self._fails_with is not None:
            raise self._fails_with
        if self._takes_seconds:
            await asyncio.sleep(self._takes_seconds)

    def _next_answer(self) -> str:
        answer = self._answers[min(self._generated, len(self._answers) - 1)]
        self._generated += 1
        return answer

    def _next_tool_calls(self) -> tuple[ToolCall, ...]:
        if self._turns >= len(self._tool_calls):
            return ()
        wanted = self._tool_calls[self._turns]
        self._turns += 1
        return wanted

    @staticmethod
    def _usage(messages: Sequence[Message]) -> Usage:
        # Not a real count, but the right shape and the right order of magnitude: roughly four
        # characters to a token. A feature that reports what a call cost therefore has something
        # to report in a test, without pulling in a tokenizer.
        asked = sum(len(message.content) for message in messages)
        return Usage(input_tokens=asked // 4, output_tokens=8)


def embedding_of(text: str) -> list[float]:
    """The same text always gives the same vector, and different texts give different ones.

    A hash is stretched into :data:`~app.llm.base.EMBEDDING_DIMENSIONS` numbers between -1 and 1.
    It means nothing - "refund" is no closer to "money" than to "hostel" - which is the point: a
    test asserting that two tickets are alike should say so by writing the texts it has chosen,
    not by hoping a real model agrees. BLAKE2b rather than SHA-256 because its digest length can
    be asked for, so the numbers come from one pass instead of a chain of them.
    """
    wanted_bytes = EMBEDDING_DIMENSIONS * 4
    digest = b""
    # BLAKE2b's digest is at most 64 bytes, so the vector is built from a few of them, each
    # seeded with its position so that no two blocks repeat.
    for block in range((wanted_bytes + 63) // 64):
        digest += hashlib.blake2b(f"{block}:{text}".encode(), digest_size=64).digest()
    numbers = struct.unpack(f"<{EMBEDDING_DIMENSIONS}I", digest[:wanted_bytes])
    # Spread across -1..1, as a real embedding is, rather than 0..1.
    return fit_to_dimensions([value / 2**31 - 1.0 for value in numbers])
