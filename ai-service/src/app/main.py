"""The application itself: what it is made of, and what it refuses to start without."""

import logging
import sys
from collections.abc import AsyncIterator
from contextlib import asynccontextmanager
from importlib.metadata import PackageNotFoundError, version

from fastapi import FastAPI

from app.db import create_pool
from app.errors import register_error_handlers
from app.llm.provider import build_provider
from app.logging_setup import configure_logging
from app.routers import classify, health, internal, kb, meta
from app.settings import Settings, SettingsError, load_settings

logger = logging.getLogger(__name__)

DESCRIPTION = (
    "The AI side of the AI Helpdesk. Every route but `/health` requires the shared secret "
    "in the `X-Internal-Token` header, because only the backend calls this service."
)


def service_version() -> str:
    """The version from the project's own metadata, so there is one place to change it."""
    try:
        return version("helpdesk-ai-service")
    except PackageNotFoundError:  # pragma: no cover - only when run without being installed
        return "0.0.0"


def create_app(settings: Settings) -> FastAPI:
    """Build an application from a given set of settings.

    Takes the settings rather than reading them, so that a test builds exactly the service
    it wants to test and never depends on the machine it runs on.
    """
    configure_logging(settings.log_level)

    @asynccontextmanager
    async def lifespan(app: FastAPI) -> AsyncIterator[None]:
        # The pool opens no connection here: the database may be asleep, and the first
        # request is what wakes it. So a database that is away does not stop the service
        # from starting - it shows up in /health instead.
        pool = create_pool(settings)
        app.state.pool = pool
        await pool.open()
        logger.info("The AI service is ready; the database pool is open but empty.")
        try:
            yield
        finally:
            await pool.close()
            logger.info("The AI service has stopped and its database pool is closed.")

    app = FastAPI(
        title="AI Helpdesk AI service",
        description=DESCRIPTION,
        version=service_version(),
        lifespan=lifespan,
    )
    app.state.settings = settings
    # One provider for the whole application. It holds an HTTP client, so building one per
    # request would open a fresh connection pool to the provider for every call. Built here
    # rather than in the lifespan so that a test which only builds the app still gets one.
    app.state.provider = build_provider(settings)
    register_error_handlers(app)
    app.include_router(health.router)
    app.include_router(internal.router)
    app.include_router(meta.router)
    app.include_router(classify.router)
    app.include_router(kb.router)
    return app


def settings_or_stop() -> Settings:
    """The settings, or a stop with a message naming what has to be set.

    Only the real start goes through here. The message is printed rather than raised so the
    log ends with the sentence that says what to do, instead of a stack trace of frames from
    inside a settings library, which says nothing about a variable that was never set.
    """
    try:
        return load_settings()
    except SettingsError as error:
        print("The AI service cannot start.", file=sys.stderr)
        print(error, file=sys.stderr)
        raise SystemExit(1) from None


# What `uvicorn app.main:app` and `fastapi dev` serve. Importing this module is therefore
# the moment the settings are read, which is what makes a missing one stop the start.
app = create_app(settings_or_stop())
