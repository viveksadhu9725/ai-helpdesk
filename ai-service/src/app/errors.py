"""One shape for every error this service answers with.

The backend answers errors as a problem document with a short machine-readable `code`
beside the human sentence, and its clients already read that `code`. This service keeps the
same habit in its own simpler form, so that a caller never has to tell two error formats
apart depending on which service answered.
"""

import logging
from http import HTTPStatus

from fastapi import FastAPI, HTTPException, Request, status
from fastapi.responses import JSONResponse
from pydantic import BaseModel, Field
from starlette.exceptions import HTTPException as StarletteHTTPException

from app.llm.base import LLMError
from app.services.extraction import DocumentError

logger = logging.getLogger(__name__)

#: What a caller is told when a language model could not answer. The backend reads this code and
#: turns it into a 503 of its own, so the browser gets one word for "the AI is not available"
#: whichever of the two services noticed.
AI_UNAVAILABLE = "AI_UNAVAILABLE"

#: What status each way of refusing a document comes back as. A file this service cannot read, or
#: holds too much text to index, is a 422: the request was put together correctly and the thing
#: inside it cannot be processed. A file that is simply too big is a 413, which is the status that
#: says so, and the one a caller can act on by sending less.
#:
#: Kept here rather than on the error, so :mod:`app.services.extraction` can say what is wrong with
#: a document without knowing anything about HTTP.
STATUS_FOR_A_DOCUMENT_ERROR: dict[str, int] = {
    DocumentError.UPLOAD_TOO_LARGE: status.HTTP_413_CONTENT_TOO_LARGE,
}

#: Every other way a document is refused.
DEFAULT_DOCUMENT_ERROR_STATUS = status.HTTP_422_UNPROCESSABLE_CONTENT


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


async def handle_llm_error(request: Request, exception: Exception) -> JSONResponse:
    """Answer 503 when a language model could not answer, whatever stopped it.

    Registered once for the whole service rather than caught in each route: a route that forgot
    would answer 500 with a stack trace, and "the AI is unavailable" is not a bug in the API.

    A timeout, a refusal and a breakdown all come out the same way. Which it was is already in
    `ai.llm_calls` and in the log; to a caller they mean one thing - this answer is not here,
    try later - and telling it apart in the API would only invite it to act on the difference.
    """
    if not isinstance(exception, LLMError):  # pragma: no cover - only type narrowing
        raise exception
    # The provider's own message, which names neither the prompt nor the answer. Logged with
    # the path, because a 503 that nobody can place is a 503 nobody can fix.
    logger.warning("The language model could not answer %s: %s", request.url.path, exception)
    body = ErrorBody(
        code=AI_UNAVAILABLE,
        detail="The AI service could not get an answer from the language model. Please try again.",
    )
    return JSONResponse(status_code=status.HTTP_503_SERVICE_UNAVAILABLE, content=body.model_dump())


async def handle_document_error(request: Request, exception: Exception) -> JSONResponse:
    """Answer with the reason a document cannot be indexed, in the admin's own terms.

    The `code` matters as much as the sentence here. The backend stores the sentence on the
    document as its error message, and reads the code to tell "there is no text in this file" from
    "there is too much of it" - two things an admin does something different about.

    Registered for the whole service rather than caught in the route, like every other error, so
    that a route added later cannot answer a 500 for a file somebody simply saved in the wrong
    format.
    """
    if not isinstance(exception, DocumentError):  # pragma: no cover - only type narrowing
        raise exception
    # The code and the path, never the document: knowing that document 11 could not be read is
    # what makes this line useful, and its contents are the institute's own policy.
    logger.warning("A document sent to %s was refused: %s", request.url.path, exception.code)
    return JSONResponse(
        status_code=STATUS_FOR_A_DOCUMENT_ERROR.get(exception.code, DEFAULT_DOCUMENT_ERROR_STATUS),
        content=ErrorBody(code=exception.code, detail=exception.detail).model_dump(),
    )


def register_error_handlers(app: FastAPI) -> None:
    """Replace the framework's default error body with this service's own."""
    app.add_exception_handler(StarletteHTTPException, handle_http_exception)
    app.add_exception_handler(LLMError, handle_llm_error)
    app.add_exception_handler(DocumentError, handle_document_error)
