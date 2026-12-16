"""The container's own health check: `python -m app.healthcheck`.

Docker and the hosting platform need to ask "is this instance working?" from inside the
container. This asks `/health` over the loopback address and succeeds only when the answer
says `up`, because a reverse proxy or a half-started server can answer 200 with something
else entirely. It lives in the image rather than in the Dockerfile as a one-line script so
that a failing check prints a sentence instead of a stack trace, and so that it can be
tested like anything else.
"""

import json
import os
import sys
import urllib.error
import urllib.request
from typing import Final

#: Longer than /health's own wait for the database, so a slow database shows up as "down"
#: with a reason rather than as a check that timed out with nothing to say.
TIMEOUT_SECONDS: Final = 8.0
DEFAULT_PORT: Final = "8000"


def health_url() -> str:
    """The address of this very container, on the port the service was told to serve."""
    return f"http://127.0.0.1:{os.environ.get('PORT', DEFAULT_PORT)}/health"


def main() -> int:
    """0 when the service reports itself up, 1 with a one-line reason otherwise."""
    url = health_url()
    try:
        with urllib.request.urlopen(url, timeout=TIMEOUT_SECONDS) as answer:
            body = json.load(answer)
    except urllib.error.HTTPError as error:
        # The expected failure: the service is running and says it cannot work, which it
        # answers with 503. The body says which part is at fault.
        print(f"{url} answered {error.code}: {error.read(200).decode(errors='replace')}")
        return 1
    except (OSError, ValueError) as error:
        # Nothing listening yet, a connection that died, or an answer that is not JSON.
        print(f"{url} could not be read: {type(error).__name__}: {error}")
        return 1

    status = body.get("status") if isinstance(body, dict) else None
    if status != "up":
        print(f"{url} reported status {status!r}")
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
