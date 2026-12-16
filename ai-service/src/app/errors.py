"""One shape for every error this service answers with.

The backend answers errors as a problem document with a short machine-readable `code`
beside the human sentence, and its clients already read that `code`. This service keeps the
same habit in its own simpler form, so that a caller never has to tell two error formats
apart depending on which service answered.
"""

from http import HTTPStatus

from fastapi import FastAPI, HTTPException, Request
from fastapi.responses import JSONResponse
from pydantic import BaseModel, Field
from starlette.exceptions import HTTPException as StarletteHTTPException


class ApiError(HTTPException):
    """An error with a code of its own, for the cases that deserve a name."""

    def __init__(self, status_code: int, code: str, detail: str) -> None:
        super().__init__(status_code=status_code, detail=detail)
        self.code = code


class ErrorBody(BaseModel):
    """What a failing request is answered with."""

    code: str = Field(description="a short name for the kind of failure, for example UNAUTHORIZED")
    detail: str = Field(description="what went wrong, in a sentence")


def code_for(status_code: int) -> str:
    """A name for a status that nothing gave a code of its own, e.g. 404 to NOT_FOUND."""
    try:
        return HTTPStatus(status_code).name
    except ValueError:
        return "ERROR"


async def handle_http_exception(request: Request, exception: Exception) -> JSONResponse:
    """Answer every refused request in the same shape, whoever raised it.

    The framework's own failures (an unknown path, a method that is not allowed) arrive here
    too and get a code derived from their status, so a caller sees one format rather than
    two. They are raised as Starlette's own exception class rather than FastAPI's subclass of
    it, which is why the handler is registered for the base type: registering the subclass
    catches only what this service raises itself, and a 404 would come back in a shape
    nothing else in the API uses.
    """
    if not isinstance(exception, StarletteHTTPException):  # pragma: no cover - only type
        raise exception
    code = getattr(exception, "code", None) or code_for(exception.status_code)
    body = ErrorBody(code=code, detail=str(exception.detail))
    return JSONResponse(
        status_code=exception.status_code,
        content=body.model_dump(),
        headers=exception.headers,
    )


def register_error_handlers(app: FastAPI) -> None:
    """Replace the framework's default error body with this service's own."""
    app.add_exception_handler(StarletteHTTPException, handle_http_exception)
