"""The one route that needs no token."""

from typing import Literal

from fastapi import APIRouter, Response, status
from pydantic import BaseModel, Field

from app.dependencies import DatabaseIsUp

router = APIRouter(tags=["health"])


class Health(BaseModel):
    """What `/health` answers."""

    status: Literal["up", "down"] = Field(
        description="up when the service can do its work, down when it cannot"
    )
    db: bool = Field(description="whether the database answered")


@router.get(
    "/health",
    summary="Is the service working?",
    description=(
        "Public, because the container's own health check and the hosting platform both "
        "call it and neither has a token. It answers 503 while the database is unreachable, "
        "so a caller that only reads the status code still sees the trouble."
    ),
    responses={503: {"model": Health, "description": "The database did not answer"}},
)
async def health(db_is_up: DatabaseIsUp, response: Response) -> Health:
    if not db_is_up:
        response.status_code = status.HTTP_503_SERVICE_UNAVAILABLE
    return Health(status="up" if db_is_up else "down", db=db_is_up)
