"""What the service is running with, for whoever has to debug it."""

from fastapi import APIRouter, Depends
from pydantic import BaseModel, ConfigDict, Field

from app.dependencies import ProviderDep
from app.errors import ErrorBody
from app.llm.base import EMBEDDING_DIMENSIONS
from app.prompts import prompt_versions
from app.security import require_internal_token

router = APIRouter(
    prefix="/v1",
    tags=["meta"],
    dependencies=[Depends(require_internal_token)],
    responses={401: {"model": ErrorBody, "description": "The shared secret was missing or wrong"}},
)


class Models(BaseModel):
    """The two models this service uses, as they were configured."""

    model_config = ConfigDict(frozen=True)

    chat: str = Field(description="the model that writes, for example gemini-3.5-flash-lite")
    embedding: str = Field(description="the model that turns text into numbers")


class Meta(BaseModel):
    """What `/v1/meta` answers."""

    # The backend's API is camelCase and its clients already read it that way, so the two
    # multi-word fields are published in that shape rather than in Python's.
    model_config = ConfigDict(frozen=True, populate_by_name=True)

    provider: str = Field(description="gemini, ollama or fake")
    models: Models
    embedding_dimensions: int = Field(
        alias="embeddingDimensions",
        description="how many numbers an embedding has, matching the database column",
    )
    prompt_versions: dict[str, str] = Field(
        alias="promptVersions",
        description=(
            "the newest version of each feature's prompt, for example "
            '{"classify": "classify_v1"}. Empty while a feature has no prompt file yet.'
        ),
    )


@router.get(
    "/meta",
    summary="What is this service running with?",
    description=(
        "The provider, the models it was configured with and the version of each feature's "
        "prompt. Every call to a model is recorded in `ai.llm_calls` against exactly these "
        "values, so this is how a row from last week is read back."
    ),
)
async def meta(provider: ProviderDep) -> Meta:
    return Meta(
        provider=provider.name,
        models=Models(chat=provider.chat_model, embedding=provider.embedding_model),
        embedding_dimensions=EMBEDDING_DIMENSIONS,
        # Read off the files rather than listed here: a feature that adds classify_v2.md is
        # reported without anybody remembering to change this.
        prompt_versions=prompt_versions(),
    )
