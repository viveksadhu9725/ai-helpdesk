"""The rows really reach the table, and the table really accepts them.

The table is created by the backend's Flyway migration and written by this service, so the
promise sits across two languages and two repositories' worth of tests. These tests apply the
backend's own migration files to a real database and then write through the real call log: an
insert that no longer matches the migration fails here rather than in a deployment, where the
only symptom is a table that quietly stays empty.
"""

import re
from collections.abc import Iterator
from pathlib import Path

import psycopg
import pytest
from psycopg.rows import dict_row
from psycopg_pool import AsyncConnectionPool

from app.db import create_pool
from app.llm.recording import CallRecord, DatabaseCallLog
from app.settings import Settings

REPOSITORY = Path(__file__).resolve().parents[2]
COMPOSE_FILE = REPOSITORY / "docker-compose.yml"
MIGRATIONS = REPOSITORY / "backend" / "src" / "main" / "resources" / "db" / "migration"
#: The baseline creates the `ai` schema, and V16 creates the table in it. The ones in between
#: are all about the backend's own tables, and `ai.llm_calls` refers to none of them.
NEEDED_MIGRATIONS = ("V1__baseline.sql", "V16__create_llm_calls.sql")

A_CALL = CallRecord(
    feature="classify",
    provider="gemini",
    model="gemini-3.5-flash-lite",
    prompt_version="classify_v1",
    latency_ms=742,
    input_tokens=310,
    output_tokens=48,
    success=True,
)


def pgvector_image() -> str:
    """The database image compose starts, so the tests and local development agree."""
    match = re.search(
        r"^\s+image:\s*(pgvector/pgvector:\S+)\s*$", COMPOSE_FILE.read_text(encoding="utf-8"), re.M
    )
    if match is None:
        raise AssertionError(f"No pgvector image found in {COMPOSE_FILE}")
    return match.group(1)


@pytest.fixture(scope="module")
def migrated_database() -> Iterator[str]:
    """A database with the backend's `ai` schema and `ai.llm_calls` in it."""
    from testcontainers.community.postgres import PostgresContainer

    with PostgresContainer(
        pgvector_image(), username="helpdesk", password="helpdesk", dbname="helpdesk", driver=None
    ) as container:
        url = container.get_connection_url()
        with psycopg.connect(url, autocommit=True) as connection:
            for migration in NEEDED_MIGRATIONS:
                connection.execute((MIGRATIONS / migration).read_text(encoding="utf-8"))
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
            await connection.execute("TRUNCATE ai.llm_calls")
        yield pool
    finally:
        await pool.close()


async def rows(pool: AsyncConnectionPool) -> list[dict[str, object]]:
    async with pool.connection() as connection:
        connection.row_factory = dict_row
        result = await connection.execute("SELECT * FROM ai.llm_calls ORDER BY id")
        return await result.fetchall()


def test_the_migration_this_depends_on_is_where_it_is_expected() -> None:
    # Without this, a renamed migration would turn every test below into a confusing error
    # about a missing file rather than a clear one about a missing migration.
    for migration in NEEDED_MIGRATIONS:
        assert (MIGRATIONS / migration).is_file(), f"{migration} is not in {MIGRATIONS}"


@pytest.mark.integration
async def test_a_call_is_written_to_the_table(pool: AsyncConnectionPool) -> None:
    await DatabaseCallLog(pool).write(A_CALL)

    [row] = await rows(pool)
    assert row["feature"] == "classify"
    assert row["provider"] == "gemini"
    assert row["model"] == "gemini-3.5-flash-lite"
    assert row["prompt_version"] == "classify_v1"
    assert row["latency_ms"] == 742
    assert row["input_tokens"] == 310
    assert row["output_tokens"] == 48
    assert row["success"] is True
    assert row["error"] is None
    assert row["created_at"] is not None


@pytest.mark.integration
async def test_the_time_of_a_call_is_stored_in_utc(pool: AsyncConnectionPool) -> None:
    await DatabaseCallLog(pool).write(A_CALL)

    [row] = await rows(pool)
    written_at = row["created_at"]
    assert hasattr(written_at, "tzinfo")
    assert written_at.utcoffset().total_seconds() == 0  # type: ignore[union-attr]


@pytest.mark.integration
async def test_a_failed_call_is_written_with_its_reason(pool: AsyncConnectionPool) -> None:
    await DatabaseCallLog(pool).write(
        CallRecord(
            feature="chat",
            provider="fake",
            model="scripted",
            latency_ms=20_000,
            success=False,
            error="timeout",
        )
    )

    [row] = await rows(pool)
    assert row["success"] is False
    assert row["error"] == "timeout"
    assert row["input_tokens"] is None


@pytest.mark.integration
async def test_every_feature_and_every_provider_the_service_has_is_accepted(
    pool: AsyncConnectionPool,
) -> None:
    # The CHECK constraints in the migration list both, so a name added in Python without the
    # migration to match is a row the database refuses. This is where that is noticed.
    log = DatabaseCallLog(pool)
    for feature in ("classify", "suggest_reply", "summarize", "chat", "embed"):
        for provider in ("gemini", "ollama", "fake"):
            await log.write(
                CallRecord(
                    feature=feature,  # type: ignore[arg-type]
                    provider=provider,
                    model="whichever",
                    latency_ms=1,
                    success=True,
                )
            )

    assert len(await rows(pool)) == 15


@pytest.mark.integration
async def test_each_call_is_written_once_and_not_once_per_connection(
    pool: AsyncConnectionPool,
) -> None:
    log = DatabaseCallLog(pool)

    await log.write(A_CALL)
    await log.write(A_CALL)

    assert len(await rows(pool)) == 2


@pytest.mark.integration
async def test_a_row_the_table_refuses_is_reported_rather_than_swallowed_here(
    pool: AsyncConnectionPool,
) -> None:
    # The call log raises; it is the wrapper above it that decides a failure to record must not
    # break the call. Swallowing it here as well would mean nothing ever complains.
    refused = CallRecord(feature="chat", provider="openai", model="x", latency_ms=1, success=True)

    with pytest.raises(psycopg.errors.CheckViolation):
        await DatabaseCallLog(pool).write(refused)
