"""The one way a language model is called, so that every call is timed and written down.

`ai.llm_calls` is how this service can be asked afterwards what it did: which feature called
which model, how long it took, what it cost and whether it worked. A record that depends on
every caller remembering to write it is not a record, so the recording is not something a
feature does - it is the object a feature is given. :class:`RecordedProvider` is an
:class:`~app.llm.base.LLMProvider` that happens to write a row, and a feature holds nothing else.

Two rules shape the whole module:

* **Recording may never break the call it is recording.** A database that is away is a reason to
  know less about a working service, not a reason to break it. Every failure to write is caught
  and complained about in the log, and the answer is returned anyway.
* **The deadline lives here too.** 20 s for a generation and 10 s for an embedding, in one place
  rather than in three providers, so all three give up at the same moment and the row that
  records the timeout is written by the code that caused it.
"""

import asyncio
import logging
import time
from collections.abc import Awaitable, Callable, Sequence
from typing import Protocol

from psycopg_pool import AsyncConnectionPool
from pydantic import BaseModel, ConfigDict, Field

from app.llm.base import (
    EMBEDDING_TIMEOUT_SECONDS,
    GENERATION_TIMEOUT_SECONDS,
    Feature,
    GenerateResult,
    LLMError,
    LLMProvider,
    LLMTimeoutError,
    Message,
    ToolSpec,
    ToolTurn,
    Usage,
)

logger = logging.getLogger(__name__)

#: The feature an embedding is recorded under, whatever asked for it. `ai.llm_calls.feature` has
#: a value of its own for it, because an embedding costs and fails separately from the feature
#: that wanted it - and a reply that is slow because its retrieval was slow is a different
#: problem from one that is slow because the model was.
EMBEDDING_FEATURE: Feature = "embed"

#: How long the row describing a call may take to write. One INSERT on a healthy database is a
#: few milliseconds; this is the point at which waiting longer cannot help, because the answer
#: being held up is worth more than the record of it.
WRITE_A_ROW_TIMEOUT_SECONDS = 2.0


class CallRecord(BaseModel):
    """One row of `ai.llm_calls`, before it is written.

    A model rather than a tuple so the shape is checked here, where a mistake is a test failure,
    rather than by the database, where it is a row that was never written.
    """

    model_config = ConfigDict(frozen=True)

    feature: Feature
    provider: str
    model: str
    prompt_version: str | None = None
    latency_ms: int = Field(ge=0)
    input_tokens: int | None = Field(default=None, ge=0)
    output_tokens: int | None = Field(default=None, ge=0)
    success: bool
    #: Why it failed, in one word: `timeout`, `refused`, `transport`. Never the prompt and never
    #: the answer: this table is read by somebody looking at the service, not at a ticket.
    error: str | None = None


class CallLog(Protocol):
    """Somewhere a record can be written. The database in a deployment, a list in a test."""

    async def write(self, record: CallRecord) -> None: ...


class DatabaseCallLog:
    """Writes a record to `ai.llm_calls`.

    The table is created by the backend's Flyway migration V16 - the backend owns every
    migration, so the database keeps a single history - and written only here. `created_at` is
    left to the column's own default, so the time comes from the database rather than from
    whichever machine happened to make the call.

    It raises when the write fails. Deciding that a failure to record must not break the call is
    :class:`RecordedProvider`'s job, in one place; swallowing it here as well would mean nothing
    ever complains.
    """

    #: Named columns rather than a positional insert, so a column added later does not quietly
    #: shift the values along.
    _INSERT = """
        INSERT INTO ai.llm_calls
            (feature, provider, model, prompt_version, latency_ms,
             input_tokens, output_tokens, success, error)
        VALUES (%(feature)s, %(provider)s, %(model)s, %(prompt_version)s, %(latency_ms)s,
                %(input_tokens)s, %(output_tokens)s, %(success)s, %(error)s)
    """

    def __init__(self, pool: AsyncConnectionPool) -> None:
        self._pool = pool

    async def write(self, record: CallRecord) -> None:
        async with self._pool.connection() as connection:
            await connection.execute(self._INSERT, record.model_dump())


class RecordedProvider:
    """A provider that writes down every call made through it.

    :param provider: the real provider. Its name and models show through unchanged, because
        everything above reads them and a wrapper reporting itself would be a lie in `/v1/meta`.
    :param call_log: where the rows go.
    :param feature: what the calls are for. Fixed when the provider is handed to a feature, so a
        feature has no way to record a call as something else, or to forget to record one.
    :param prompt_version: the version of the prompt the feature loaded, for example
        `classify_v1`. There is none for a call that uses no prompt file.
    :param generation_timeout: seconds a generation may take. Only a test passes this.
    :param embedding_timeout: seconds an embedding may take. Only a test passes this.
    """

    def __init__(
        self,
        provider: LLMProvider,
        call_log: CallLog,
        *,
        feature: Feature,
        prompt_version: str | None = None,
        generation_timeout: float = GENERATION_TIMEOUT_SECONDS,
        embedding_timeout: float = EMBEDDING_TIMEOUT_SECONDS,
    ) -> None:
        self._provider = provider
        self._call_log = call_log
        self._feature = feature
        self._prompt_version = prompt_version
        self._generation_timeout = generation_timeout
        self._embedding_timeout = embedding_timeout

    @property
    def name(self) -> str:
        return self._provider.name

    @property
    def chat_model(self) -> str:
        return self._provider.chat_model

    @property
    def embedding_model(self) -> str:
        return self._provider.embedding_model

    async def generate(
        self,
        messages: Sequence[Message],
        *,
        json_schema: dict[str, object] | None = None,
        temperature: float = 0.2,
        max_tokens: int = 1024,
    ) -> GenerateResult:
        async def call() -> GenerateResult:
            return await self._provider.generate(
                messages,
                json_schema=json_schema,
                temperature=temperature,
                max_tokens=max_tokens,
            )

        result = await self._timed(
            call,
            feature=self._feature,
            model=self._provider.chat_model,
            deadline=self._generation_timeout,
        )
        return result

    async def generate_with_tools(
        self,
        messages: Sequence[Message],
        tools: Sequence[ToolSpec],
        *,
        temperature: float = 0.2,
    ) -> ToolTurn:
        async def call() -> ToolTurn:
            return await self._provider.generate_with_tools(
                messages, tools, temperature=temperature
            )

        return await self._timed(
            call,
            feature=self._feature,
            model=self._provider.chat_model,
            deadline=self._generation_timeout,
        )

    async def embed(self, texts: Sequence[str]) -> list[list[float]]:
        async def call() -> list[list[float]]:
            return await self._provider.embed(texts)

        return await self._timed(
            call,
            feature=EMBEDDING_FEATURE,
            model=self._provider.embedding_model,
            deadline=self._embedding_timeout,
        )

    async def _timed[T](
        self,
        call: Callable[[], Awaitable[T]],
        *,
        feature: Feature,
        model: str,
        deadline: float,
    ) -> T:
        """Run one call under its deadline, and write down what happened either way."""
        started = time.perf_counter()
        try:
            async with asyncio.timeout(deadline):
                answer = await call()
        except TimeoutError as error:
            # asyncio.timeout raises TimeoutError, which says nothing about a model. Note that
            # a cancelled task raises CancelledError, which is not caught here: a client that
            # hung up is not the model being slow, and counting it as one would put a timeout
            # in the table for every abandoned request.
            await self._record(self._failure(feature, model, started, LLMTimeoutError.kind))
            raise LLMTimeoutError(
                f"the {feature} call did not finish within {deadline:g} s"
            ) from error
        except LLMError as error:
            await self._record(self._failure(feature, model, started, error.kind))
            raise
        except Exception as error:
            # A bug in this service is still a call that was made and did not work. It is
            # recorded for what it is and raised on, because nobody can use it as an answer.
            await self._record(self._failure(feature, model, started, type(error).__name__))
            raise
        await self._record(
            CallRecord(
                feature=feature,
                provider=self._provider.name,
                # What answered, not what was asked for: when the answers change and nothing
                # else did, this is the first question.
                model=_model_of(answer, model),
                prompt_version=self._prompt_version,
                latency_ms=_since(started),
                input_tokens=_usage_of(answer).input_tokens,
                output_tokens=_usage_of(answer).output_tokens,
                success=True,
            )
        )
        return answer

    def _failure(self, feature: Feature, model: str, started: float, error: str) -> CallRecord:
        """The row for a call that did not work.

        It names the provider and the model, because a row saying only that something failed is
        the one row nobody can act on - and failures are what this table is read for. No tokens:
        there was no answer to count.
        """
        return CallRecord(
            feature=feature,
            provider=self._provider.name,
            model=model,
            prompt_version=self._prompt_version,
            latency_ms=_since(started),
            success=False,
            error=error,
        )

    async def _record(self, record: CallRecord) -> None:
        """Write the row, or complain about not being able to and carry on.

        Every exception is caught on purpose, including the ones that are usually a mistake to
        catch: there is no failure here worth turning a working answer into a 500.

        The write has a deadline of its own because the call's deadline is already spent by the
        time we get here. Without one, a saturated connection pool would hold a good answer for
        another :data:`app.db.WAIT_FOR_A_CONNECTION_SECONDS` - past the point where the backend
        has given up listening. A failed write must not break the call, and neither must a slow
        one.
        """
        try:
            async with asyncio.timeout(WRITE_A_ROW_TIMEOUT_SECONDS):
                await self._call_log.write(record)
        except Exception as error:
            logger.error(
                "A %s call to %s was not recorded (%s: %s).",
                record.feature,
                record.provider,
                type(error).__name__,
                error,
            )
            logger.debug("A call was not recorded", exc_info=True)


def _since(started: float) -> int:
    """Milliseconds since `started`, measured by a clock that cannot go backwards."""
    return max(0, round((time.perf_counter() - started) * 1000))


def _model_of(answer: object, asked_for: str) -> str:
    return getattr(answer, "model", None) or asked_for


def _usage_of(answer: object) -> Usage:
    usage = getattr(answer, "usage", None)
    return usage if isinstance(usage, Usage) else Usage()
