"""What routes ask for: the running service's settings, its pool, its database state, and the
provider a feature calls a model through."""

from collections.abc import Callable
from typing import Annotated

from fastapi import Depends, Request
from psycopg_pool import AsyncConnectionPool

from app.db import database_answers
from app.llm.base import Feature, LLMProvider
from app.llm.recording import CallLog, DatabaseCallLog, RecordedProvider
from app.prompts import load_prompt
from app.services.kb_chunks import ChunkStore, DatabaseChunkStore
from app.settings import Settings


def get_settings(request: Request) -> Settings:
    """The settings this application was built with."""
    settings: Settings = request.app.state.settings
    return settings


def get_provider(request: Request) -> LLMProvider:
    """The language-model provider this application was built with.

    One per application, built when it starts: a provider holds an HTTP client, and building one
    per request would open a new connection pool to Google for every call.
    """
    provider: LLMProvider = request.app.state.provider
    return provider


def get_pool(request: Request) -> AsyncConnectionPool:
    """The pool opened by the application's lifespan."""
    pool: AsyncConnectionPool = request.app.state.pool
    return pool


def get_call_log(pool: Annotated[AsyncConnectionPool, Depends(get_pool)]) -> CallLog:
    """Where a record of each call to a model is written. A dependency of its own so that a test
    can keep the rows in a list instead of needing a database for a question about a prompt."""
    return DatabaseCallLog(pool)


def get_chunk_store(pool: Annotated[AsyncConnectionPool, Depends(get_pool)]) -> ChunkStore:
    """Where a document's chunks are written. A dependency of its own for the same reason the call
    log is one: a test about the ingest pipeline can keep the rows in a dictionary, and the one
    about the table writes through the real store against the real migration."""
    return DatabaseChunkStore(pool)


async def database_is_up(pool: Annotated[AsyncConnectionPool, Depends(get_pool)]) -> bool:
    """Whether the database answers. A dependency of its own, so a test can replace it."""
    return await database_answers(pool)


#: The features that call a model without a prompt file of their own. An embedding is not asked
#: anything - there is no system message, so there is no version of one to record, and
#: `ai.llm_calls.prompt_version` is left empty for those rows (V16 says so in its own comment).
#: Listed rather than discovered, so that a feature whose prompt file is simply missing still
#: fails loudly instead of quietly recording calls against no version at all.
FEATURES_WITHOUT_A_PROMPT: frozenset[Feature] = frozenset({"embed"})

SettingsDep = Annotated[Settings, Depends(get_settings)]
ProviderDep = Annotated[LLMProvider, Depends(get_provider)]
CallLogDep = Annotated[CallLog, Depends(get_call_log)]
ChunkStoreDep = Annotated[ChunkStore, Depends(get_chunk_store)]
DatabaseIsUp = Annotated[bool, Depends(database_is_up)]


def provider_for(feature: Feature) -> Callable[[LLMProvider, CallLog], LLMProvider]:
    """The provider a route hands to one feature: the real one, wrapped so that every call through
    it is timed, held to its deadline and written to `ai.llm_calls` as this feature.

    This is the only way a feature is given a model, and it is given nothing else, so a call it
    does not record is a call it cannot make and it cannot record one as another feature.

    The prompt version comes from the file the feature will load, not from a constant: both this
    and the feature itself ask :func:`~app.prompts.load_prompt`, so the version in the row is the
    version of the text that was sent, and a new `_v2` file changes both at once. A feature in
    :data:`FEATURES_WITHOUT_A_PROMPT` has no file to load and records no version.

    :param feature: one of the names `ai.llm_calls.feature` accepts, which must also be the name of
        the feature's prompt files unless it is listed in :data:`FEATURES_WITHOUT_A_PROMPT`.
    """
    prompt_version = None if feature in FEATURES_WITHOUT_A_PROMPT else load_prompt(feature).version

    def dependency(provider: ProviderDep, call_log: CallLogDep) -> LLMProvider:
        return RecordedProvider(provider, call_log, feature=feature, prompt_version=prompt_version)

    return dependency
