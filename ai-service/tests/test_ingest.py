"""The ingest deadline, and the arithmetic it rests on.

Ingesting a document is the one piece of work in this service that is minutes rather than
seconds, so the number it is allowed to take is not a guess. It is calculated from two caps - how
much text one document may hold, and how many chunks go into one call to a provider - and these
tests hold the calculation together: change a cap without changing the deadline and one of them
fails, which is the point. The alternative is a constant in a comment that was true once.
"""

import time
from collections.abc import Sequence
from math import ceil

import pytest

from app.llm.base import EMBEDDING_TIMEOUT_SECONDS, GENERATION_TIMEOUT_SECONDS
from app.llm.fake import FakeProvider
from app.services.chunking import MIN_CHUNK_CHARACTERS, OVERLAP_CHARACTERS, chunk
from app.services.embeddings import EMBEDDING_BATCH_SIZE
from app.services.extraction import MAX_DOCUMENT_CHARACTERS, PLAIN_TEXT, DocumentError
from app.services.ingest import (
    INGEST_TIMEOUT_SECONDS,
    MAX_UPLOAD_BYTES,
    MINIMUM_ADVANCE_PER_CHUNK,
    OTHER_WORK_ALLOWANCE_SECONDS,
    WORST_CASE_BATCHES,
    WORST_CASE_CHUNKS,
    index_document,
)
from app.services.kb_chunks import NewChunk

#: The biggest document this service accepts, as text: real sentences, so the chunker has
#: paragraph and sentence boundaries to find rather than one unbroken run.
A_DOCUMENT_AT_THE_LIMIT = ("Fees are due on the fifth of each month. " * 25 + "\n\n") * (
    MAX_DOCUMENT_CHARACTERS // (41 * 25 + 2)
)


class Nowhere:
    """A chunk store that keeps only what it was last given."""

    def __init__(self) -> None:
        self.chunks: list[NewChunk] = []

    async def replace(
        self, document_id: int, chunks: Sequence[NewChunk], embedding_model: str
    ) -> None:
        self.chunks = list(chunks)

    async def delete(self, document_id: int) -> int:
        return 0


def test_the_deadline_pays_for_the_worst_case_it_allows() -> None:
    every_batch_taking_as_long_as_it_may = WORST_CASE_BATCHES * EMBEDDING_TIMEOUT_SECONDS

    assert (
        every_batch_taking_as_long_as_it_may + OTHER_WORK_ALLOWANCE_SECONDS
        <= INGEST_TIMEOUT_SECONDS
    )


def test_the_worst_case_is_worked_out_from_the_caps_and_not_written_down() -> None:
    # The *shortest* a chunk may be, not the longest: a chunk ends at the last boundary in its
    # window and the window opens at MIN_CHUNK_CHARACTERS.
    assert MINIMUM_ADVANCE_PER_CHUNK == MIN_CHUNK_CHARACTERS - OVERLAP_CHARACTERS
    chunks = ceil(MAX_DOCUMENT_CHARACTERS / MINIMUM_ADVANCE_PER_CHUNK)

    assert chunks == WORST_CASE_CHUNKS
    assert ceil(chunks / EMBEDDING_BATCH_SIZE) == WORST_CASE_BATCHES


def test_the_ingest_deadline_is_far_longer_than_an_ordinary_call() -> None:
    # The point of the separate constant: nobody should be able to reuse the 20-second
    # generation deadline here, or this one for a question about one ticket.
    assert INGEST_TIMEOUT_SECONDS > GENERATION_TIMEOUT_SECONDS * 3


def test_the_largest_document_allowed_really_does_fit_in_the_worst_case() -> None:
    """The cap is in characters and the arithmetic is in chunks, so the two are checked against
    a real document rather than trusted to agree."""
    assert len(A_DOCUMENT_AT_THE_LIMIT) <= MAX_DOCUMENT_CHARACTERS
    assert len(A_DOCUMENT_AT_THE_LIMIT) > MAX_DOCUMENT_CHARACTERS * 0.95, "not a real test of it"

    assert len(chunk(A_DOCUMENT_AT_THE_LIMIT)) <= WORST_CASE_CHUNKS


def test_the_upload_limit_is_the_one_the_backend_enforces() -> None:
    assert MAX_UPLOAD_BYTES == 10 * 1024 * 1024


async def test_the_whole_pipeline_over_the_largest_document_is_seconds_not_minutes() -> None:
    """What the work actually costs when the provider itself is free.

    The deadline above is sized for a real provider, where each batch may take its full ten
    seconds. This is the other end of the range: with the fake provider, everything that is not
    the network - reading, normalising, chunking, hashing out 768 numbers per chunk, handing them
    to the store - is a fraction of the allowance kept for it. If this ever stops being true, the
    cost has moved into this service's own code, which is worth knowing.
    """
    store = Nowhere()
    started = time.perf_counter()

    chunks = await index_document(
        document_id=1,
        title="A document at the limit",
        content_type=PLAIN_TEXT,
        data=A_DOCUMENT_AT_THE_LIMIT.encode("utf-8"),
        provider=FakeProvider(),
        store=store,
    )

    took = time.perf_counter() - started
    assert chunks == len(store.chunks) > 80
    assert took < OTHER_WORK_ALLOWANCE_SECONDS / 2, f"the pipeline took {took:.1f} s"


async def test_a_file_over_the_upload_limit_is_refused_before_it_is_read() -> None:
    store = Nowhere()
    provider = FakeProvider()

    with pytest.raises(DocumentError) as refused:
        await index_document(
            document_id=1,
            title="Far too much",
            content_type=PLAIN_TEXT,
            data=b"f" * (MAX_UPLOAD_BYTES + 1),
            provider=provider,
            store=store,
        )

    assert refused.value.code == DocumentError.UPLOAD_TOO_LARGE
    assert provider.calls == [], "nothing should have been embedded"
    assert store.chunks == []
