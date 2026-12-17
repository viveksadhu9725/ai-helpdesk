"""Indexing one uploaded document: extract, chunk, embed, store.

**Why this is allowed to take a minute and a half.** Every other call to a model in this service
is one short answer about one ticket, and the backend waits 25 seconds for it. Ingesting a
document is a different shape of work: a hundred chunks is several calls to a provider, each with
its own ten-second deadline, and the total is arithmetic rather than a guess. The backend's
ordinary deadline would turn a perfectly healthy ingest into `AI_UNAVAILABLE`, which reads as an
outage when it is really a design mistake.

So the ingest path has a deadline of its own, :data:`INGEST_TIMEOUT_SECONDS`, and the amount of
text it will accept is capped at what that deadline can pay for. Nobody waits for it: the backend
stores the document and commits it as `PENDING` before calling this, and the call happens on a
background thread. The only thing a long deadline costs is one of those threads.

:data:`INGEST_TIMEOUT_SECONDS` is calculated from the caps rather than written down, so the two
cannot drift apart. Raise :data:`~app.services.extraction.MAX_DOCUMENT_CHARACTERS` and the
deadline moves with it; lower
:data:`~app.services.embeddings.EMBEDDING_BATCH_SIZE` and it moves the other way.
"""

import asyncio
import logging
from math import ceil
from typing import Final

from app.llm.base import EMBEDDING_TIMEOUT_SECONDS, LLMProvider, LLMTimeoutError
from app.services.chunking import MIN_CHUNK_CHARACTERS, OVERLAP_CHARACTERS, chunk
from app.services.embeddings import EMBEDDING_BATCH_SIZE, embed_all
from app.services.extraction import MAX_DOCUMENT_CHARACTERS, DocumentError, extract
from app.services.kb_chunks import ChunkStore, NewChunk

logger = logging.getLogger(__name__)

#: The largest file this service will take. The backend refuses anything bigger before it stores
#: a byte, and Spring's own multipart limits refuse it before that; this is the third of the three
#: and the one that protects this service from a caller that is not the backend.
#:
#: It bounds the bytes, not the work: a 10 MB PDF of scanned pages holds no text at all, and a
#: 200 KB Markdown file can hold more than :data:`MAX_DOCUMENT_CHARACTERS`. What bounds the work
#: is that cap, checked on the text once it has been extracted.
MAX_UPLOAD_BYTES: Final[int] = 10 * 1024 * 1024

#: The least a chunk moves through the document: the *shortest* a chunk may be, less the overlap
#: the next one repeats.
#:
#: The shortest, not the longest. A chunk is at most `MAX_CHUNK_CHARACTERS`, but it ends at the
#: last paragraph or sentence boundary in its window, and the earliest that window allows is
#: `MIN_CHUNK_CHARACTERS` - so a document of short, unpunctuated paragraphs produces chunks of
#: about half the maximum. Using the maximum here understated the worst case by a factor of two
#: and a half, which is the kind of mistake a comment cannot catch and
#: `test_the_largest_document_allowed_really_does_fit_in_the_worst_case` did.
MINIMUM_ADVANCE_PER_CHUNK: Final[int] = MIN_CHUNK_CHARACTERS - OVERLAP_CHARACTERS

#: How many chunks the largest document allowed can become, at worst.
WORST_CASE_CHUNKS: Final[int] = ceil(MAX_DOCUMENT_CHARACTERS / MINIMUM_ADVANCE_PER_CHUNK)

#: And how many calls to a provider that is.
WORST_CASE_BATCHES: Final[int] = ceil(WORST_CASE_CHUNKS / EMBEDDING_BATCH_SIZE)

#: What the deadline allows for everything that is not a call to a provider: reading the text out
#: of a large PDF, cutting it up, and one transaction writing a few hundred rows. Measured rather
#: than guessed - chunking five million characters takes 53 ms and the fake provider embeds five
#: thousand chunks in 2.3 s - and then rounded up a long way, because the one unbounded piece is
#: pypdf reading a file somebody else produced.
OTHER_WORK_ALLOWANCE_SECONDS: Final[float] = 25.0

#: The whole ingest's deadline: every batch of embeddings taking as long as it is allowed to, plus
#: the allowance above. 105 seconds today. The backend waits a little longer than this (see
#: `AiClient.KB_INGEST_READ_TIMEOUT`), so that when the clock runs out it is this service that
#: notices, records the failed call in `ai.llm_calls` and answers - rather than the backend seeing
#: a dead socket and guessing.
INGEST_TIMEOUT_SECONDS: Final[float] = (
    WORST_CASE_BATCHES * EMBEDDING_TIMEOUT_SECONDS + OTHER_WORK_ALLOWANCE_SECONDS
)


async def index_document(
    *,
    document_id: int,
    title: str,
    content_type: str,
    data: bytes,
    provider: LLMProvider,
    store: ChunkStore,
) -> int:
    """Index one document and answer with how many chunks it became.

    :param provider: already bound to the `embed` feature, so every batch is recorded and held to
        its own deadline.
    :raises DocumentError: the file is too big, the wrong kind, unreadable, or holds more text
        than this service indexes. Nothing is stored and the document's existing chunks, if it had
        any, are untouched.
    :raises LLMError: a provider failed or the whole ingest ran out of time. The same promise
        holds: the chunks that were there before are still there, because they are only replaced
        once every vector is in hand.
    """
    if len(data) > MAX_UPLOAD_BYTES:
        raise DocumentError(
            DocumentError.UPLOAD_TOO_LARGE,
            f"This file is larger than the {MAX_UPLOAD_BYTES // (1024 * 1024)} MB this service "
            f"accepts.",
        )
    try:
        async with asyncio.timeout(INGEST_TIMEOUT_SECONDS):
            return await _indexed(document_id, title, content_type, data, provider, store)
    except TimeoutError as error:
        # Nothing was written: the chunks are replaced in the last step, so running out of time
        # anywhere before it leaves the document exactly as it was.
        logger.warning(
            "Indexing document %d (%r) did not finish within %g s.",
            document_id,
            title,
            INGEST_TIMEOUT_SECONDS,
        )
        raise LLMTimeoutError(
            f"indexing the document did not finish within {INGEST_TIMEOUT_SECONDS:g} s"
        ) from error


async def _indexed(
    document_id: int,
    title: str,
    content_type: str,
    data: bytes,
    provider: LLMProvider,
    store: ChunkStore,
) -> int:
    """The four steps, in order.

    Extraction and chunking run on a worker thread. They are ordinary blocking Python - pypdf
    parses a file, a regular expression walks a string - and on the event loop a large PDF would
    hold up every other request this service is serving, `/health` included. It would also make
    the deadline above a fiction, because a timeout can only fire at an `await`.
    """
    text = await asyncio.to_thread(extract, data, content_type)
    chunks = await asyncio.to_thread(chunk, text)
    if not chunks:  # pragma: no cover - extract() has already refused an empty document
        raise DocumentError(DocumentError.UNREADABLE, "This file holds no text.")
    vectors = await embed_all([piece.text for piece in chunks], provider)
    await store.replace(
        document_id,
        [
            NewChunk(index=index, content=piece.text, embedding=tuple(vector))
            for index, (piece, vector) in enumerate(zip(chunks, vectors, strict=True))
        ],
        provider.embedding_model,
    )
    # The title and the count, never the text. A knowledge-base document is the institute's own
    # policy and the log of a service is not where it belongs; the title is what makes a line
    # about document 11 worth reading.
    logger.info("Indexed document %d (%r) as %d chunks.", document_id, title, len(chunks))
    return len(chunks)
