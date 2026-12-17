"""Putting a knowledge-base document into the index, and taking it out again.

Both routes are the backend's: an admin uploads a document to the backend, which stores it, and
then calls this service to have it indexed. Nothing here knows about users or permissions, which
is why both routes are behind the shared secret and nothing else.
"""

from typing import Annotated

from fastapi import APIRouter, Depends, File, Form, UploadFile
from pydantic import BaseModel, Field

from app.dependencies import ChunkStoreDep, provider_for
from app.errors import AI_UNAVAILABLE, ErrorBody
from app.llm.base import LLMProvider
from app.security import require_internal_token
from app.services.extraction import (
    MARKDOWN,
    MAX_DOCUMENT_CHARACTERS,
    PDF,
    PLAIN_TEXT,
    DocumentError,
)
from app.services.ingest import MAX_UPLOAD_BYTES, index_document

router = APIRouter(
    prefix="/v1/kb",
    tags=["knowledge base"],
    dependencies=[Depends(require_internal_token)],
    responses={
        401: {"model": ErrorBody, "description": "The shared secret was missing or wrong"},
        413: {"model": ErrorBody, "description": "The file is larger than this service accepts"},
        422: {
            "model": ErrorBody,
            "description": "The file cannot be read, holds no text, is of a kind this service "
            "does not read, or holds more text than it indexes",
        },
        503: {
            "model": ErrorBody,
            "description": f"The embeddings could not be produced, or indexing ran out of time "
            f"({AI_UNAVAILABLE})",
        },
    },
)

#: The model, wrapped so that every batch of embeddings is recorded as an `embed` call. Embedding
#: uses no prompt, so no prompt version is recorded against those rows.
EmbedderDep = Annotated[LLMProvider, Depends(provider_for("embed"))]


class Indexed(BaseModel):
    """What indexing a document answers."""

    chunks: int = Field(ge=0, description="how many chunks the document was split into")


class Deleted(BaseModel):
    """What removing a document's chunks answers."""

    deleted: int = Field(ge=0, description="how many chunks were removed")


@router.post(
    "/documents",
    summary="Index one knowledge-base document",
    description=(
        f"Reads the text out of the file, splits it into overlapping chunks, embeds each chunk "
        f"and makes those the document's chunks - replacing whatever was there before, in one "
        f"transaction, so a failure part way through leaves the old chunks rather than none.\n\n"
        f"Accepts `{PDF}`, `{PLAIN_TEXT}` and `{MARKDOWN}`, up to "
        f"{MAX_UPLOAD_BYTES // (1024 * 1024)} MB and "
        f"{MAX_DOCUMENT_CHARACTERS:,} characters of text. A PDF with no text in it - a scan - is "
        f"refused rather than indexed as an empty document."
    ),
)
async def index(
    model: EmbedderDep,
    store: ChunkStoreDep,
    file: Annotated[UploadFile, File(description="the document itself")],
    documentId: Annotated[  # noqa: N803 - the JSON spelling the backend's API uses throughout
        int, Form(ge=1, description="the id of the row in the backend's kb_documents")
    ],
    title: Annotated[str, Form(min_length=1, description="what the document is called")],
) -> Indexed:
    _small_enough(file)
    return Indexed(
        chunks=await index_document(
            document_id=documentId,
            title=title,
            # The declared type, which the backend has already checked against the file's own
            # first bytes. Checked again in extraction, where an unsupported one is refused.
            content_type=(file.content_type or "").split(";")[0].strip().lower(),
            data=await file.read(),
            provider=model,
            store=store,
        )
    )


def _small_enough(file: UploadFile) -> None:
    """Refuse a file too big to index before reading it, rather than after.

    `index_document` checks the size as well, and has to: it is the function's own promise and it
    can be called with bytes somebody already holds. But by the time it runs, `await file.read()`
    has pulled the whole upload into memory, so the check there cannot protect this service from a
    caller sending half a gigabyte - which is most of what the cap is for. Starlette reports the
    size from the part's own headers, before any of it is read.
    """
    if file.size is not None and file.size > MAX_UPLOAD_BYTES:
        raise DocumentError(
            DocumentError.UPLOAD_TOO_LARGE,
            f"This file is larger than the {MAX_UPLOAD_BYTES // (1024 * 1024)} MB this service "
            f"accepts.",
        )


@router.delete(
    "/documents/{document_id}",
    summary="Remove one document's chunks",
    description=(
        "Deletes every chunk of this document and answers with how many there were; a document "
        "with none is answered with zero rather than a 404.\n\n"
        "Deleting the document itself in the backend already removes its chunks, because the "
        "foreign key cascades, and that is the authoritative way it happens. This route is how "
        "the AI service can clear its own schema without the backend."
    ),
)
async def remove(document_id: int, store: ChunkStoreDep) -> Deleted:
    return Deleted(deleted=await store.delete(document_id))
