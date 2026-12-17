"""The chunks really reach `ai.kb_chunks`, and the table really accepts them.

Like `test_llm_call_log.py`: the promise sits across two languages - the backend's Flyway
migration creates the table and this service writes to it - so these tests apply the real
migration to a real database and write through the real store. An insert that no longer matches
the migration fails here, rather than in a deployment where the only symptom is a knowledge base
that stays empty.
"""

import re
from collections.abc import Iterator
from pathlib import Path

import psycopg
import pytest
from psycopg.rows import dict_row
from psycopg_pool import AsyncConnectionPool

from app.db import create_pool
from app.llm.base import EMBEDDING_DIMENSIONS
from app.llm.fake import embedding_of
from app.services.kb_chunks import DatabaseChunkStore, NewChunk
from app.settings import Settings

REPOSITORY = Path(__file__).resolve().parents[2]
COMPOSE_FILE = REPOSITORY / "docker-compose.yml"
MIGRATIONS = REPOSITORY / "backend" / "src" / "main" / "resources" / "db" / "migration"
#: The baseline creates the `ai` schema and the `vector` extension, V2 creates the `users` table
#: that `kb_documents.uploaded_by` points at, and V17 creates both of this feature's tables.
#: Everything in between is about the backend's own tables and none of it is referred to here.
NEEDED_MIGRATIONS = ("V1__baseline.sql", "V2__create_users.sql", "V17__create_kb_documents.sql")

A_MODEL = "gemini-embedding-2"


def pgvector_image() -> str:
    """The database image compose starts, so the tests and local development agree."""
    match = re.search(
        r"^\s+image:\s*(pgvector/pgvector:\S+)\s*$", COMPOSE_FILE.read_text(encoding="utf-8"), re.M
    )
    if match is None:
        raise AssertionError(f"No pgvector image found in {COMPOSE_FILE}")
    return match.group(1)


def chunk_at(index: int, content: str = "Fees are due on the fifth.") -> NewChunk:
    return NewChunk(index=index, content=content, embedding=tuple(embedding_of(content)))


@pytest.fixture(scope="module")
def migrated_database() -> Iterator[str]:
    """A database with `public.kb_documents`, `ai.kb_chunks`, and one document to hang them on."""
    from testcontainers.community.postgres import PostgresContainer

    with PostgresContainer(
        pgvector_image(), username="helpdesk", password="helpdesk", dbname="helpdesk", driver=None
    ) as container:
        url = container.get_connection_url()
        with psycopg.connect(url, autocommit=True) as connection:
            for migration in NEEDED_MIGRATIONS:
                connection.execute((MIGRATIONS / migration).read_text(encoding="utf-8"))
            connection.execute(
                "INSERT INTO users (email, password_hash, full_name, role, created_at, updated_at) "
                "VALUES ('admin@northbridge.example', 'x', 'An Admin', 'ADMIN', now(), now())"
            )
        yield url


@pytest.fixture
async def pool(migrated_database: str) -> AsyncConnectionPool:
    settings = Settings(
        _env_file=None,
        database_url=migrated_database,
        internal_token="a-token",
        backend_url="http://backend.invalid",
    )
    pool = create_pool(settings)
    await pool.open()
    try:
        async with pool.connection() as connection:
            await connection.execute("DELETE FROM ai.kb_chunks")
            await connection.execute("DELETE FROM public.kb_documents")
            await connection.execute(
                "INSERT INTO public.kb_documents "
                "(id, title, filename, content_type, size_bytes, content, uploaded_by) "
                "OVERRIDING SYSTEM VALUE "
                "VALUES (1, 'Refund policy', 'refunds.md', 'text/markdown', 42, 'x'::bytea, "
                "(SELECT id FROM users LIMIT 1))"
            )
        yield pool
    finally:
        await pool.close()


async def rows(pool: AsyncConnectionPool) -> list[dict[str, object]]:
    async with pool.connection() as connection:
        connection.row_factory = dict_row
        result = await connection.execute("SELECT * FROM ai.kb_chunks ORDER BY chunk_index")
        return await result.fetchall()


def test_the_migrations_these_depend_on_are_where_they_are_expected() -> None:
    for migration in NEEDED_MIGRATIONS:
        assert (MIGRATIONS / migration).is_file(), f"{migration} is not in {MIGRATIONS}"


@pytest.mark.integration
async def test_a_chunk_is_written_with_its_embedding(pool: AsyncConnectionPool) -> None:
    await DatabaseChunkStore(pool).replace(1, [chunk_at(0)], A_MODEL)

    [row] = await rows(pool)
    assert row["document_id"] == 1
    assert row["chunk_index"] == 0
    assert row["content"] == "Fees are due on the fifth."
    assert row["embedding_model"] == A_MODEL
    assert len(row["embedding"].to_list()) == EMBEDDING_DIMENSIONS
    assert row["created_at"] is not None


@pytest.mark.integration
async def test_every_chunk_of_a_document_is_written(pool: AsyncConnectionPool) -> None:
    chunks = [chunk_at(index, f"Paragraph {index} of the policy.") for index in range(40)]

    await DatabaseChunkStore(pool).replace(1, chunks, A_MODEL)

    written = await rows(pool)
    assert [row["chunk_index"] for row in written] == list(range(40))
    assert [row["content"] for row in written] == [piece.content for piece in chunks]


@pytest.mark.integration
async def test_indexing_again_replaces_the_chunks_rather_than_adding_to_them(
    pool: AsyncConnectionPool,
) -> None:
    store = DatabaseChunkStore(pool)
    await store.replace(
        1, [chunk_at(0, "The old policy."), chunk_at(1, "More old policy.")], A_MODEL
    )

    await store.replace(1, [chunk_at(0, "The new policy.")], A_MODEL)

    assert [row["content"] for row in await rows(pool)] == ["The new policy."]


@pytest.mark.integration
async def test_a_failed_write_leaves_the_chunks_that_were_already_there(
    pool: AsyncConnectionPool,
) -> None:
    """The one that matters: replacing is a delete and an insert, and a failure between them must
    not leave a document with nothing. A chunk whose content is blank breaks a CHECK constraint,
    which is a failure the database itself raises half way through the inserts."""
    store = DatabaseChunkStore(pool)
    await store.replace(1, [chunk_at(0, "The policy that is already indexed.")], A_MODEL)

    with pytest.raises(psycopg.errors.CheckViolation):
        await store.replace(1, [chunk_at(0, "A new first chunk."), chunk_at(1, "   ")], A_MODEL)

    assert [row["content"] for row in await rows(pool)] == ["The policy that is already indexed."]


@pytest.mark.integration
async def test_deleting_a_documents_chunks_says_how_many_there_were(
    pool: AsyncConnectionPool,
) -> None:
    store = DatabaseChunkStore(pool)
    await store.replace(1, [chunk_at(0), chunk_at(1), chunk_at(2)], A_MODEL)

    assert await store.delete(1) == 3
    assert await rows(pool) == []


@pytest.mark.integration
async def test_deleting_a_document_with_no_chunks_is_not_an_error(
    pool: AsyncConnectionPool,
) -> None:
    assert await DatabaseChunkStore(pool).delete(404) == 0


@pytest.mark.integration
async def test_deleting_the_document_takes_its_chunks_with_it(pool: AsyncConnectionPool) -> None:
    """The authoritative deleter is the foreign key, not the route above. This is the test of that
    sentence in V17."""
    await DatabaseChunkStore(pool).replace(1, [chunk_at(0), chunk_at(1)], A_MODEL)

    async with pool.connection() as connection:
        await connection.execute("DELETE FROM public.kb_documents WHERE id = 1")

    assert await rows(pool) == []


@pytest.mark.integration
async def test_chunks_cannot_be_written_for_a_document_that_does_not_exist(
    pool: AsyncConnectionPool,
) -> None:
    with pytest.raises(psycopg.errors.ForeignKeyViolation):
        await DatabaseChunkStore(pool).replace(999, [chunk_at(0)], A_MODEL)


@pytest.mark.integration
async def test_the_same_chunk_index_cannot_be_written_twice(pool: AsyncConnectionPool) -> None:
    with pytest.raises(psycopg.errors.UniqueViolation):
        await DatabaseChunkStore(pool).replace(
            1, [chunk_at(0), chunk_at(0, "Another one.")], A_MODEL
        )


@pytest.mark.integration
async def test_an_embedding_of_the_wrong_size_is_refused_by_the_column(
    pool: AsyncConnectionPool,
) -> None:
    """The last line of defence. The providers already promise 768 numbers; this is the database
    saying it would not have taken anything else."""
    with pytest.raises(psycopg.errors.DataException):
        await DatabaseChunkStore(pool).replace(
            1, [NewChunk(index=0, content="Too few numbers.", embedding=(0.1, 0.2))], A_MODEL
        )
