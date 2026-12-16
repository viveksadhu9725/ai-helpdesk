"""Logging for a container: one line per event, on standard output, nothing to a file.

A container has no persistent disk and no log rotation. Docker, compose and the hosting
platform all read standard output, which is where the backend's logs go as well.
"""

import logging
import sys

from app.settings import LogLevel

LINE_FORMAT = "%(asctime)s %(levelname)-5s %(name)s - %(message)s"
TIME_FORMAT = "%Y-%m-%dT%H:%M:%S%z"


def configure_logging(level: LogLevel) -> None:
    """Send every log line to standard output at the chosen level.

    `force=True` replaces handlers that are already there, so the level is the one asked for
    even when something (uvicorn, a test runner) has configured logging first.
    """
    logging.basicConfig(
        level=level,
        stream=sys.stdout,
        format=LINE_FORMAT,
        datefmt=TIME_FORMAT,
        force=True,
    )
