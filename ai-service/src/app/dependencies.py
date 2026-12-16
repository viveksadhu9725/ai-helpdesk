"""What routes ask for: the running service's settings, its pool, and its database state."""

from typing import Annotated

from fastapi import Depends, Request
from psycopg_pool import AsyncConnectionPool

from app.db import database_answers
from app.settings import Settings


def get_settings(request: Request) -> Settings:
    """The settings this application was built with."""
    settings: Settings = request.app.state.settings
    return settings


def get_pool(request: Request) -> AsyncConnectionPool:
    """The pool opened by the application's lifespan."""
    pool: AsyncConnectionPool = request.app.state.pool
    return pool


async def database_is_up(pool: Annotated[AsyncConnectionPool, Depends(get_pool)]) -> bool:
    """Whether the database answers. A dependency of its own, so a test can replace it."""
    return await database_answers(pool)


SettingsDep = Annotated[Settings, Depends(get_settings)]
DatabaseIsUp = Annotated[bool, Depends(database_is_up)]
