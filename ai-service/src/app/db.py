"""The connection pool for the database this service shares with the backend.

The backend owns every table and every migration; this service reads and writes the `ai`
schema only. The pool here holds **nothing while the service is idle**, for the same reason
the backend's does: the hosted database suspends itself after a few minutes without a
query, and an idle connection to a suspended database is a dead connection that the next
request has to discover and replace. Holding none means there is nothing to go stale, and
no keep-alive ping keeps the database awake (and billable) around the clock.
"""

import logging

from pgvector.psycopg import register_vector_async
from psycopg import AsyncConnection
from psycopg_pool import AsyncConnectionPool

from app.settings import Settings

logger = logging.getLogger(__name__)

#: At most five connections, matching the backend's deployment. One small instance against a
#: database that allows about a hundred is nowhere near the limit.
MAX_CONNECTIONS = 5
#: How long the driver may spend opening a new connection, including waking the database.
CONNECT_TIMEOUT_SECONDS = 20
#: How long a request may wait for a connection from the pool before giving up.
WAIT_FOR_A_CONNECTION_SECONDS = 30
#: The health check waits far less: it is called by the container and by the platform, and
#: an answer of "the database is not reachable" is more useful to them than a long silence.
HEALTH_CHECK_WAIT_SECONDS = 5
#: An unused connection is closed again after a minute, so an idle service holds none.
IDLE_BEFORE_CLOSING_SECONDS = 60
#: No connection is kept longer than ten minutes, however busy the service is.
CONNECTION_LIFETIME_SECONDS = 600


async def prepare_connection(connection: AsyncConnection) -> None:
    """Teach a fresh connection the `vector` type, so embeddings are passed as values.

    Without this, a vector has to be built and read back as a string on every query. The
    type comes from the `vector` extension, which the backend's first migration creates, so
    a database the backend has never started against cannot serve this service: registering
    fails, the connection is not handed out, and `/health` reports the database as down.
    That is the honest answer - this service cannot store an embedding there.
    """
    await register_vector_async(connection)


def create_pool(settings: Settings) -> AsyncConnectionPool:
    """Build the pool. It opens no connection until something asks for one."""
    return AsyncConnectionPool(
        conninfo=settings.database_url,
        # Opening an async pool from its constructor is deprecated in psycopg 3, and the
        # application opens and closes it with its own lifespan anyway.
        open=False,
        min_size=0,
        max_size=MAX_CONNECTIONS,
        max_idle=IDLE_BEFORE_CLOSING_SECONDS,
        max_lifetime=CONNECTION_LIFETIME_SECONDS,
        timeout=WAIT_FOR_A_CONNECTION_SECONDS,
        kwargs={
            "connect_timeout": CONNECT_TIMEOUT_SECONDS,
            # Shows up in pg_stat_activity, so a connection can be traced back to this
            # service rather than to "some client of the helpdesk database".
            "application_name": "helpdesk-ai-service",
        },
        configure=prepare_connection,
        # Ask the database whether a connection is still alive before handing it out. It
        # costs one round trip per request and saves the request that would otherwise get a
        # connection the database closed while it sat in the pool.
        check=AsyncConnectionPool.check_connection,
        name="helpdesk-ai-service",
    )


async def database_answers(pool: AsyncConnectionPool) -> bool:
    """Whether the database answered a trivial query, waiting only briefly for it."""
    try:
        async with pool.connection(timeout=HEALTH_CHECK_WAIT_SECONDS) as connection:
            await connection.execute("SELECT 1")
    except Exception as error:
        # Any failure means the same thing to a health check, so every one is caught. The
        # kind and the message are both logged, at a level a deployment really runs at: the
        # failure this design expects - a database without the `vector` extension, where
        # preparing the connection fails - is only diagnosable from the message, and
        # "ProgrammingError" on its own would send somebody looking in the wrong place.
        # Checked rather than assumed: psycopg's connection errors name the host and the
        # port, not the password.
        logger.warning("The database did not answer (%s: %s)", type(error).__name__, error)
        logger.debug("The database did not answer", exc_info=True)
        return False
    return True
