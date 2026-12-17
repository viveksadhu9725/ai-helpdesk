"""POST and DELETE /v1/kb/documents: what gets stored, and what gets refused.

Every test runs against the fake provider and a chunk store kept in a list, so these are tests
of the pipeline - extract, chunk, embed, store - rather than of a model or a database. The
database's own half is `test_kb_chunks.py`, which writes through the real store against the real
migration.
"""

from collections.abc import Iterator, Sequence
from contextlib import contextmanager

import pytest
from fastapi.testclient import TestClient

from app.dependencies import get_call_log, get_chunk_store, get_provider
from app.llm.base import EMBEDDING_DIMENSIONS, LLMProvider, LLMTransportError
from app.llm.fake import FakeProvider
from app.llm.recording import CallRecord
from app.main import create_app
from app.security import INTERNAL_TOKEN_HEADER
from app.services.chunking import MAX_CHUNK_CHARACTERS, OVERLAP_CHARACTERS
from app.services.embeddings import EMBEDDING_BATCH_SIZE
from app.services.extraction import (
    MARKDOWN,
    MAX_DOCUMENT_CHARACTERS,
    PDF,
    PLAIN_TEXT,
    DocumentError,
)
from app.services.ingest import MAX_UPLOAD_BYTES
from app.services.kb_chunks import NewChunk
from app.settings import Settings
from pdfs import pdf_of, pdf_with_no_text

A_POLICY = (
    "# Refunds\n\nA refund is considered within fourteen days of payment.\n\n"
    "# Fees\n\nFees are due on the fifth of the month."
)

#: Long enough to need more than one batch of embeddings, so a failure can happen part way
#: through. One chunk advances MAX - OVERLAP characters.
LONG_ENOUGH_FOR_TWO_BATCHES = "A sentence about fees and refunds. " * (
    (EMBEDDING_BATCH_SIZE + 1) * (MAX_CHUNK_CHARACTERS - OVERLAP_CHARACTERS) // 35
)


class RecordsInMemory:
    def __init__(self) -> None:
        self.records: list[CallRecord] = []

    async def write(self, record: CallRecord) -> None:
        self.records.append(record)


class ChunksInMemory:
    """The chunk store, kept in a dictionary. Replaces a document's chunks all at once, like the
    real one, so a half-finished ingest cannot leave half the chunks here either."""

    def __init__(self) -> None:
        self.by_document: dict[int, list[NewChunk]] = {}
        self.models: dict[int, str] = {}

    async def replace(
        self, document_id: int, chunks: Sequence[NewChunk], embedding_model: str
    ) -> None:
        self.by_document[document_id] = list(chunks)
        self.models[document_id] = embedding_model

    async def delete(self, document_id: int) -> int:
        return len(self.by_document.pop(document_id, []))


class FailsAfterTheFirstBatch(FakeProvider):
    """Embeds the first batch and then breaks - a provider that runs out of quota half way."""

    def __init__(self) -> None:
        super().__init__()
        self.batches = 0

    async def embed(self, texts: Sequence[str]) -> list[list[float]]:
        self.batches += 1
        if self.batches > 1:
            raise LLMTransportError("the provider stopped answering")
        return await super().embed(texts)


class Service:
    def __init__(
        self,
        client: TestClient,
        provider: LLMProvider,
        store: ChunksInMemory,
        log: RecordsInMemory,
    ) -> None:
        self.client = client
        self.provider = provider
        self.store = store
        self.log = log

    def upload(
        self,
        token: str,
        *,
        document_id: int = 11,
        title: str = "Refund policy",
        filename: str = "refunds.md",
        content_type: str = MARKDOWN,
        content: bytes = A_POLICY.encode("utf-8"),
    ) -> tuple[int, dict[str, object]]:
        response = self.client.post(
            "/v1/kb/documents",
            files={"file": (filename, content, content_type)},
            data={"documentId": str(document_id), "title": title},
            headers={INTERNAL_TOKEN_HEADER: token},
        )
        return response.status_code, response.json()

    def indexed(self, token: str, **upload: object) -> dict[str, object]:
        status, answered = self.upload(token, **upload)  # type: ignore[arg-type]
        assert status == 200, answered
        return answered

    def remove(self, token: str, document_id: int) -> tuple[int, dict[str, object]]:
        response = self.client.delete(
            f"/v1/kb/documents/{document_id}", headers={INTERNAL_TOKEN_HEADER: token}
        )
        return response.status_code, response.json()


@contextmanager
def service_with(settings: Settings, provider: LLMProvider) -> Iterator[Service]:
    app = create_app(settings)
    store = ChunksInMemory()
    log = RecordsInMemory()
    app.dependency_overrides[get_provider] = lambda: provider
    app.dependency_overrides[get_call_log] = lambda: log
    app.dependency_overrides[get_chunk_store] = lambda: store
    try:
        with TestClient(app) as client:
            yield Service(client, provider, store, log)
    finally:
        app.dependency_overrides.clear()


@pytest.fixture
def service(settings: Settings) -> Iterator[Service]:
    with service_with(settings, FakeProvider()) as running:
        yield running


def test_an_uploaded_document_is_answered_with_the_number_of_chunks(
    service: Service, internal_token: str
) -> None:
    assert service.indexed(internal_token) == {"chunks": 1}


def test_the_chunks_are_stored_against_the_document_in_order(
    service: Service, internal_token: str
) -> None:
    service.indexed(internal_token, content=LONG_ENOUGH_FOR_TWO_BATCHES.encode("utf-8"))

    chunks = service.store.by_document[11]
    assert len(chunks) > EMBEDDING_BATCH_SIZE
    assert [piece.index for piece in chunks] == list(range(len(chunks)))
    assert all(piece.content.strip() for piece in chunks)


def test_every_chunk_is_stored_with_an_embedding_of_the_agreed_size(
    service: Service, internal_token: str
) -> None:
    service.indexed(internal_token)

    [chunk] = service.store.by_document[11]
    assert len(chunk.embedding) == EMBEDDING_DIMENSIONS
    assert service.store.models[11] == service.provider.embedding_model


def test_each_batch_of_embeddings_is_recorded_as_a_call(
    service: Service, internal_token: str
) -> None:
    service.indexed(internal_token, content=LONG_ENOUGH_FOR_TWO_BATCHES.encode("utf-8"))

    assert len(service.log.records) == 2
    assert {record.feature for record in service.log.records} == {"embed"}
    assert {record.prompt_version for record in service.log.records} == {None}
    assert all(record.success for record in service.log.records)


def test_the_text_of_a_pdf_is_what_gets_indexed(service: Service, internal_token: str) -> None:
    service.indexed(
        internal_token,
        filename="fees.pdf",
        content_type=PDF,
        content=pdf_of("Fees are due on the fifth."),
    )

    [chunk] = service.store.by_document[11]
    assert chunk.content == "Fees are due on the fifth."


def test_without_the_shared_secret_nothing_is_indexed(
    service: Service, internal_token: str
) -> None:
    status, answered = service.upload("not-the-token")

    assert status == 401
    assert answered["code"] == "UNAUTHORIZED"
    assert service.store.by_document == {}


def test_a_scanned_pdf_is_refused_and_says_what_to_do(
    service: Service, internal_token: str
) -> None:
    status, answered = service.upload(
        internal_token, filename="scan.pdf", content_type=PDF, content=pdf_with_no_text(pages=2)
    )

    assert status == 422
    assert answered["code"] == "DOCUMENT_UNREADABLE"
    assert "OCR" in answered["detail"]
    assert service.store.by_document == {}


def test_a_document_with_too_much_text_is_refused(service: Service, internal_token: str) -> None:
    status, answered = service.upload(internal_token, content=b"f" * (MAX_DOCUMENT_CHARACTERS + 1))

    assert status == 422
    assert answered["code"] == "DOCUMENT_TOO_LARGE"
    assert service.store.by_document == {}


def test_a_kind_of_file_this_service_does_not_read_is_refused(
    service: Service, internal_token: str
) -> None:
    status, answered = service.upload(
        internal_token, filename="policy.docx", content_type="application/msword", content=b"junk"
    )

    assert status == 422
    assert answered["code"] == "UNSUPPORTED_CONTENT_TYPE"


def test_a_file_bigger_than_the_upload_limit_is_refused(
    service: Service, internal_token: str
) -> None:
    status, answered = service.upload(internal_token, content=b"f" * (MAX_UPLOAD_BYTES + 1))

    assert status == 413
    assert answered["code"] == "UPLOAD_TOO_LARGE"
    assert service.store.by_document == {}


def test_an_empty_file_is_refused(service: Service, internal_token: str) -> None:
    status, answered = service.upload(internal_token, content=b"")

    assert status == 422
    assert answered["code"] == "DOCUMENT_UNREADABLE"


def test_indexing_a_document_again_replaces_its_chunks(
    service: Service, internal_token: str
) -> None:
    service.indexed(internal_token, content=b"The first version of the policy.")
    service.indexed(internal_token, content=b"The second version of the policy.")

    [chunk] = service.store.by_document[11]
    assert chunk.content == "The second version of the policy."


async def test_a_reindex_that_fails_half_way_leaves_the_old_chunks_alone(
    settings: Settings, internal_token: str
) -> None:
    with service_with(settings, FakeProvider()) as first:
        first.indexed(internal_token, content=b"The policy that is already indexed.")
        already_there = list(first.store.by_document[11])

    provider = FailsAfterTheFirstBatch()
    with service_with(settings, provider) as again:
        again.store.by_document[11] = already_there
        status, answered = again.upload(
            internal_token, content=LONG_ENOUGH_FOR_TWO_BATCHES.encode("utf-8")
        )

        assert status == 503
        assert answered["code"] == "AI_UNAVAILABLE"
        assert provider.batches == 2, "the failure has to happen after a batch has succeeded"
        assert again.store.by_document[11] == already_there


def test_deleting_a_document_removes_its_chunks(service: Service, internal_token: str) -> None:
    service.indexed(internal_token, content=LONG_ENOUGH_FOR_TWO_BATCHES.encode("utf-8"))
    how_many = len(service.store.by_document[11])

    status, answered = service.remove(internal_token, 11)

    assert status == 200
    assert answered == {"deleted": how_many}
    assert 11 not in service.store.by_document


def test_deleting_a_document_that_has_no_chunks_is_not_an_error(
    service: Service, internal_token: str
) -> None:
    assert service.remove(internal_token, 404) == (200, {"deleted": 0})


def test_without_the_shared_secret_nothing_is_deleted(
    service: Service, internal_token: str
) -> None:
    service.indexed(internal_token)

    response = service.client.delete("/v1/kb/documents/11")

    assert response.status_code == 401
    assert 11 in service.store.by_document


def test_the_document_is_not_written_to_the_log(
    service: Service, internal_token: str, caplog: pytest.LogCaptureFixture
) -> None:
    secret = "The gate code for the hostel is 4821."

    with caplog.at_level("INFO", logger="app"):
        service.indexed(internal_token, content=secret.encode("utf-8"))

    assert caplog.records, "something should have been logged"
    assert all(secret not in record.getMessage() for record in caplog.records)
    assert all("4821" not in record.getMessage() for record in caplog.records)


def test_plain_text_is_read_as_well_as_markdown(service: Service, internal_token: str) -> None:
    service.indexed(
        internal_token, filename="fees.txt", content_type=PLAIN_TEXT, content=b"Fees are due."
    )

    [chunk] = service.store.by_document[11]
    assert chunk.content == "Fees are due."


def test_a_file_too_big_is_refused_before_it_is_read(service: Service, internal_token: str) -> None:
    """The cap has to be checked on the size the part declares, not after `await file.read()`.

    Checked only inside `index_document`, the whole upload is already in memory by the time
    anybody looks at its length - so the limit would be protecting the database and not this
    service.
    """
    status, answered = service.upload(
        internal_token, content=b"x" * (MAX_UPLOAD_BYTES + 1), title="Far too much"
    )

    assert status == 413
    assert answered["code"] == DocumentError.UPLOAD_TOO_LARGE
    assert service.store.by_document == {}
