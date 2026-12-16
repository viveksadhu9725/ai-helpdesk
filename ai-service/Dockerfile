# =============================================================================
# The AI service as a container image.
#
# Build from the repository root:
#   docker build -t helpdesk-ai-service ./ai-service
# or, together with the database, the mail server and the backend:
#   docker compose --profile full up --build
#
# Base images are pinned to an exact version AND its digest, so the same
# Dockerfile always produces the same runtime, today and in six months. Update
# the version and the digest together when a new Python 3.12 patch comes out.
# =============================================================================

# -----------------------------------------------------------------------------
# Stage 1: install the dependencies into a virtual environment.
# uv is copied in from its own published image rather than downloaded with a
# script, so the build fetches nothing it has not pinned.
# -----------------------------------------------------------------------------
FROM python:3.12.16-slim-bookworm@sha256:44cf1793efa7c7a476bb0f2cff81443f4a072c90c1cb127e2924933daa3e8c64 AS build

COPY --from=ghcr.io/astral-sh/uv:0.11.28@sha256:0f36cb9361a3346885ca3677e3767016687b5a170c1a6b88465ec14aefec90aa /uv /bin/uv

# UV_COMPILE_BYTECODE: write the .pyc files during the build instead of on the
#   first request, which is paid once here rather than by whoever arrives first.
# UV_LINK_MODE=copy: the cache and the environment are on different layers, so
#   hard-linking is not possible and uv would warn about it on every build.
# UV_PYTHON_DOWNLOADS=never: use the Python in the image, never fetch another.
ENV UV_COMPILE_BYTECODE=1 \
	UV_LINK_MODE=copy \
	UV_PYTHON_DOWNLOADS=never

# The same path as in the final image: a virtual environment records its own
# location, so one built at /build/.venv would not work from /app/.venv.
WORKDIR /app

# The dependency list first, without any source code. Docker caches the result of
# every step, so as long as these two files do not change, the dependencies are
# taken from the cache. Changing one Python file therefore installs nothing again.
# --locked fails if uv.lock does not match pyproject.toml, so an image can never
# be built from dependencies nobody committed.
COPY pyproject.toml uv.lock ./
RUN uv sync --locked --no-dev --no-install-project

# Now the source. A change below this line invalidates only the steps below it.
COPY src/ src/

# --no-editable installs the service as a real package inside the environment
# instead of a link back to ./src, so the final image needs the environment only.
# Tests are NOT run here, on purpose: CI runs them on every push and pull request,
# and the ones that need PostgreSQL would need a Docker daemon inside this build.
RUN uv sync --locked --no-dev --no-editable

# -----------------------------------------------------------------------------
# Stage 2: the image that actually ships.
# Only Python and the finished environment. No uv, no cache, no source tree,
# no test suite.
# -----------------------------------------------------------------------------
FROM python:3.12.16-slim-bookworm@sha256:44cf1793efa7c7a476bb0f2cff81443f4a072c90c1cb127e2924933daa3e8c64

LABEL org.opencontainers.image.title="AI Helpdesk AI service" \
	org.opencontainers.image.description="Classification, retrieval and the customer assistant of the AI Helpdesk" \
	org.opencontainers.image.source="https://github.com/viveksadhu9725/ai-helpdesk" \
	org.opencontainers.image.licenses="MIT"

# A normal user, so a break-in inside the container does not start as root. The
# same ids as the backend's image, for the same reasons:
#   -r  system account (no ageing, no password)   -M  no home directory
#   -s /usr/sbin/nologin  nobody can open a shell as this user, not even with su
RUN groupadd -g 10001 -r helpdesk \
	&& useradd -u 10001 -r -g helpdesk -M -s /usr/sbin/nologin helpdesk

WORKDIR /app

# The environment stays owned by root and readable by everyone, which is what
# matters here: the service can read its code and cannot write it, so nothing
# that gets in through the service can leave code behind for a restart to run.
COPY --from=build /app/.venv /app/.venv

USER helpdesk:helpdesk

# PYTHONUNBUFFERED: print each log line when it happens rather than when a buffer
#   fills, so `docker logs` shows what is going on while it is going on.
# PYTHONDONTWRITEBYTECODE: the .pyc files are already in the image from the build
#   stage, and the running user cannot write to /app anyway.
ENV PYTHONUNBUFFERED=1 \
	PYTHONDONTWRITEBYTECODE=1 \
	PATH="/app/.venv/bin:$PATH"

# No port is fixed in the image, so one image serves whatever port a platform asks
# for. Hosting platforms set PORT and then check that something listens there.
# EXPOSE only documents the local default - by itself it opens nothing.
EXPOSE 8000

# Is the service answering, and is its database reachable? /health returns
# {"status":"up",...} only when both are true, so the check reads the body instead
# of trusting the status code: a reverse proxy or a half-started server can answer
# 200 with something else entirely. The request never leaves the container
# (127.0.0.1) and the port is worked out exactly as the service works it out.
#
# Python makes the request itself rather than curl or wget, neither of which is in
# this base image: installing one would add a package, and its CVEs, to every
# deployment in order to make one HTTP call that Python can already make. The check
# is a module in the image (app/healthcheck.py) rather than a one-liner here, so a
# failure prints a sentence a dashboard can show instead of a stack trace, and so
# that it is tested like everything else.
#
# The timings are short because this service starts in about a second. A database
# that has suspended itself answers the first query in a third of a second once
# it wakes (measured on the backend's own deployment), well inside the five
# seconds /health waits for it.
HEALTHCHECK --interval=15s --timeout=10s --start-period=20s --retries=3 \
	CMD ["python", "-m", "app.healthcheck"]

# Shell form with exec, so ${PORT} is expanded and uvicorn still becomes process 1
# and receives the platform's SIGTERM itself. A command-line option beats uvicorn's
# own UVICORN_* environment variables, so PORT is the only thing that moves this
# service and nothing can quietly win against it (the backend learned that the hard
# way with SERVER_PORT).
ENTRYPOINT ["/bin/sh", "-c", "exec uvicorn app.main:app --host 0.0.0.0 --port ${PORT:-8000}"]
