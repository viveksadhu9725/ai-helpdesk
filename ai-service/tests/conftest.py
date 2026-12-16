"""Settings every test shares.

The application is built from a Settings object, so each test can create one of its own.
These values are placeholders: nothing in the test suite connects to the address below
unless the test says so, and the token is only ever compared with itself.
"""

import asyncio
import os
import sys
from collections.abc import Callable, Mapping

import pytest

from app.settings import Settings

TEST_TOKEN = "a-token-only-the-tests-know"


@pytest.fixture
def internal_token() -> str:
    """The secret the test application is configured with."""
    return TEST_TOKEN


@pytest.fixture
def settings() -> Settings:
    return Settings(
        _env_file=None,
        database_url="postgresql://helpdesk:helpdesk@127.0.0.1:5432/helpdesk",
        internal_token=TEST_TOKEN,
        backend_url="http://backend.invalid",
    )


# Importing app.main builds the application from the environment, which is exactly what a
# real start does, so the variables have to be there before any test module is imported.
# `setdefault` leaves a value already in the environment alone.
os.environ.setdefault("DATABASE_URL", "postgresql://helpdesk:helpdesk@127.0.0.1:5432/helpdesk")
os.environ.setdefault("INTERNAL_TOKEN", TEST_TOKEN)
os.environ.setdefault("BACKEND_URL", "http://backend.invalid")


if sys.platform == "win32":
    # Psycopg's async mode cannot run on Windows' default ProactorEventLoop; it refuses with
    # "Psycopg cannot use the 'ProactorEventLoop'" and every connection attempt fails. The
    # tests therefore run on a selector loop, which is also what the service gets from
    # `fastapi dev` and what Linux uses anyway (see docs/DECISIONS.md).
    def pytest_asyncio_loop_factories(
        config: pytest.Config, item: pytest.Item
    ) -> Mapping[str, Callable[[], asyncio.AbstractEventLoop]]:
        return {"selector": asyncio.SelectorEventLoop}
