"""Who may call this service: the backend, and nothing else.

There are no user accounts here. The backend holds a secret that this service also holds,
and sends it with every call. The customer's own token travels separately, inside the
request body, and is only ever passed back to the backend - this service never checks it.
"""

import hmac
import logging
from typing import Annotated

from fastapi import Depends, Request, status
from fastapi.security import APIKeyHeader

from app.dependencies import SettingsDep
from app.errors import ApiError

logger = logging.getLogger(__name__)

INTERNAL_TOKEN_HEADER = "X-Internal-Token"

#: Declared as a security scheme so the API description says how to call this service, and
#: Swagger UI offers a field for the token. auto_error=False because the refusal below has
#: to look like every other error this service answers with.
internal_token_scheme = APIKeyHeader(
    name=INTERNAL_TOKEN_HEADER,
    scheme_name="InternalToken",
    auto_error=False,
    description="The secret shared with the backend (its AI_INTERNAL_TOKEN).",
)


def require_internal_token(
    request: Request,
    settings: SettingsDep,
    presented: Annotated[str | None, Depends(internal_token_scheme)],
) -> None:
    """Let the request through only when it carries the shared secret.

    The comparison takes the same time whatever the two values are. A plain `==` stops at
    the first character that differs, and the time it takes therefore says how much of a
    guess was right, which is enough to find a secret one character at a time.
    """
    expected = settings.internal_token.get_secret_value()
    # Bytes, not text: a constant-time comparison of strings raises on anything outside
    # ASCII, so a header with an accent in it would be a 500 instead of a refusal.
    if presented is None or not hmac.compare_digest(
        presented.encode("utf-8"), expected.encode("utf-8")
    ):
        # The answer says nothing about which of the two it was; the log does, because the
        # difference matters to whoever is configuring the two services.
        reason = "without the header" if presented is None else "with a token that does not match"
        logger.warning("Refused a call to %s %s.", request.url.path, reason)
        raise ApiError(
            status_code=status.HTTP_401_UNAUTHORIZED,
            code="UNAUTHORIZED",
            detail=f"A valid {INTERNAL_TOKEN_HEADER} header is required.",
        )
