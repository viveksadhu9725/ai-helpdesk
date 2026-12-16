"""The connection pool: what it holds, what it teaches a connection, and what it reports."""

import re
from collections.abc import Iterator
from pathlib import Path

import psycopg
import pytest
from pgvector import Vector
from psycopg_pool import PoolClosed
from testcontainers.community.postgres import PostgresContainer

from app.db import create_pool, database_answers
from app.settings import Settings

COMPOSE_FILE = Path(__file__).resolve().parents[2] / "docker-compose.yml"


def pgvector_image() -> str:
    """The database image compose starts, so the tests and local development agree.

    Read out of docker-compose.yml rather than written here twice: a version bumped in one
    place and not the other is exactly the difference these tests exist to catch. The CI
    path filter lists docker-compose.yml for this reason.
    """
    match = re.search(
        r"^\s+image:\s*(pgvector/pgvector:\S+)\s*$", COMPOSE_FILE.read_text(encoding="utf-8"), re.M
    )
    if match is None:
        raise AssertionError(f"No pgvector image found in {COMPOSE_FILE}")
    return match.group(1)


def test_the_database_image_is_the_one_compose_starts() -> None:
    assert pgvector_image().startswith("pgvector/pgvector:")


async def test_an_unreachable_database_is_reported_rather_than_raised() -> None:
    # Port 1 is reserved and nothing listens there, so the connection is refused at once.
    # /health has to answer "down" instead of failing, which is what this proves.
    settings = Settings(
        _env_file=None,
        database_url="postgresql://helpdesk:helpdesk@127.0.0.1:1/helpdesk",
        internal_token="a-token",
        backend_url="http://backend.invalid",
    )
    pool = create_pool(settings)
    await pool.open()
    try:
        assert await database_answers(pool) is False
    finally:
        await pool.close()


@pytest.fixture(scope="module")
def database() -> Iterator[str]:
    """A real PostgreSQL with pgvector, with the extension the backend's first migration adds."""
    with PostgresContainer(
        pgvector_image(), username="helpdesk", password="helpdesk", dbname="helpdesk", driver=None
    ) as container:
        url = container.get_connection_url()
        with psycopg.connect(url, autocommit=True) as connection:
            connection.execute("CREATE EXTENSION IF NOT EXISTS vector")
        yield url


@pytest.fixture
def settings(database: str) -> Settings:
    return Settings(
        _env_file=None,
        database_url=database,
        internal_token="a-token",
        backend_url="http://backend.invalid",
    )


@pytest.mark.integration
async def test_the_pool_holds_no_connection_until_one_is_needed(settings: Settings) -> None:
    pool = create_pool(settings)
    await pool.open()
    try:
        # The hosted database suspends itself while nothing queries it, so a connection kept
        # open over a quiet spell is a dead connection the next request has to discover.
        assert pool.get_stats().get("pool_size", 0) == 0

        async with pool.connection() as connection:
            await connection.execute("SELECT 1")

        assert pool.get_stats()["pool_size"] == 1
    finally:
        await pool.close()


@pytest.mark.integration
async def test_the_database_answers(settings: Settings) -> None:
    pool = create_pool(settings)
    await pool.open()
    try:
        assert await database_answers(pool) is True
    finally:
        await pool.close()


@pytest.mark.integration
async def test_a_connection_from_the_pool_speaks_the_vector_type(settings: Settings) -> None:
    pool = create_pool(settings)
    await pool.open()
    try:
        async with pool.connection() as connection:
            result = await connection.execute("SELECT %s::vector", (Vector([1.0, 2.0, 3.0]),))
            row = await result.fetchone()
    finally:
        await pool.close()

    assert row is not None
    # A plain connection would hand back the text '[1,2,3]'. A registered one hands back the
    # value, which is what the retrieval code in the next tasks will rely on.
    assert row[0].to_list() == [1.0, 2.0, 3.0]


@pytest.mark.integration
async def test_the_pool_closes_its_connections_when_the_service_stops(settings: Settings) -> None:
    pool = create_pool(settings)
    await pool.open()
    async with pool.connection() as connection:
        await connection.execute("SELECT 1")
    await pool.close()

    with pytest.raises(PoolClosed):
        async with pool.connection():
            pass  # pragma: no cover - the pool is closed, so this never runs
