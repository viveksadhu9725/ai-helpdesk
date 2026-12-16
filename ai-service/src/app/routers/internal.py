"""Routes only the backend may call. Everything this service does will live under /v1."""

from typing import Literal

from fastapi import APIRouter, Depends
from pydantic import BaseModel, Field

from app.errors import ErrorBody
from app.security import require_internal_token

#: The guard sits on the router, so every route added here is protected by being added at
#: all. A route cannot forget it, which is the point: forgetting is the likely mistake.
router = APIRouter(
    prefix="/v1",
    tags=["internal"],
    dependencies=[Depends(require_internal_token)],
    responses={401: {"model": ErrorBody, "description": "The shared secret was missing or wrong"}},
)


class Pong(BaseModel):
    """What `/v1/ping` answers."""

    status: Literal["ok"] = Field(description="always ok; reaching this route is the answer")


@router.get(
    "/ping",
    summary="Is the shared secret right?",
    description=(
        "Answers `ok` to a caller that holds the shared secret, and 401 to anyone else. It "
        "touches nothing else, so it says exactly one thing: the two services agree on the "
        "token."
    ),
)
async def ping() -> Pong:
    return Pong(status="ok")
