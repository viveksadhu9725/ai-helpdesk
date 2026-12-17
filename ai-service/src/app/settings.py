"""Everything the service is told by its environment, read once at startup.

A service that starts half-configured fails later and somewhere else: a missing
``DATABASE_URL`` first shows up as a connection error on the first request, and a missing
``INTERNAL_TOKEN`` only as a comparison against nothing. In a container nobody is watching
the log, so the service refuses to start instead, with one message that names every
variable that has to be set. The backend does the same thing (see ``RequiredSettings``).
"""

from collections.abc import Sequence
from typing import Annotated, Literal

from pydantic import BeforeValidator, Field, SecretStr, ValidationError
from pydantic_settings import BaseSettings, SettingsConfigDict

LogLevel = Literal["DEBUG", "INFO", "WARNING", "ERROR"]

#: Which language model the service talks to. The same three names are a CHECK constraint on
#: `ai.llm_calls.provider`, so a name added here needs a migration to match.
ProviderName = Literal["gemini", "ollama", "fake"]

#: What each provider cannot work without. Only the chosen one's settings are required: with
#: Gemini configured, an empty OLLAMA_CHAT_MODEL in .env is not a problem, because nothing is
#: going to read it.
WHAT_EACH_PROVIDER_NEEDS: dict[ProviderName, tuple[str, ...]] = {
    "gemini": ("GEMINI_API_KEY", "GEMINI_CHAT_MODEL", "GEMINI_EMBED_MODEL"),
    "ollama": ("OLLAMA_BASE_URL", "OLLAMA_CHAT_MODEL", "OLLAMA_EMBED_MODEL"),
    "fake": (),
}

#: What each variable is for, shown when it is missing or unusable. Never a value: the text
#: ends up in a log other people read, and a rejected value may be a mistyped secret.
WHAT_EACH_SETTING_IS_FOR: dict[str, str] = {
    "DATABASE_URL": (
        "DATABASE_URL: the database this service shares with the backend, for example "
        "postgresql://helpdesk:helpdesk@localhost:5432/helpdesk"
    ),
    "INTERNAL_TOKEN": (
        "INTERNAL_TOKEN: the shared secret the backend sends in X-Internal-Token; it must be "
        "the backend's own AI_INTERNAL_TOKEN"
    ),
    "BACKEND_URL": ("BACKEND_URL: the backend's base address, for example http://localhost:8080"),
    "LOG_LEVEL": "LOG_LEVEL: one of DEBUG, INFO, WARNING or ERROR",
    "LLM_PROVIDER": (
        "LLM_PROVIDER: which language model to use, one of gemini, ollama or fake "
        "(fake answers from a script, needs nothing, and is what the tests use)"
    ),
    "GEMINI_API_KEY": (
        "GEMINI_API_KEY: a key from Google AI Studio; required when LLM_PROVIDER=gemini"
    ),
    "GEMINI_CHAT_MODEL": (
        "GEMINI_CHAT_MODEL: the Gemini model that writes, for example gemini-3.5-flash-lite; "
        "check which models are free before choosing one"
    ),
    "GEMINI_EMBED_MODEL": (
        "GEMINI_EMBED_MODEL: the Gemini model that turns text into numbers, for example "
        "gemini-embedding-2"
    ),
    "OLLAMA_BASE_URL": (
        "OLLAMA_BASE_URL: the Ollama server's address, for example http://localhost:11434"
    ),
    "OLLAMA_CHAT_MODEL": (
        "OLLAMA_CHAT_MODEL: an installed Ollama model that writes, for example llama3.2:3b"
    ),
    "OLLAMA_EMBED_MODEL": (
        "OLLAMA_EMBED_MODEL: an installed Ollama model that embeds, for example nomic-embed-text"
    ),
}


def _stripped(value: object) -> object:
    return value.strip() if isinstance(value, str) else value


def _stripped_or_absent(value: object) -> object:
    """Turn text that is only whitespace into `None`, so it reads as unset rather than as "".

    `env_ignore_empty` drops a variable that is exactly empty, but `FOO=<space>` survives it.
    Without this a trailing space in .env becomes an empty model name, which starts the service,
    reports it healthy, and then fails every call at the provider.
    """
    stripped = value.strip() if isinstance(value, str) else value
    return None if stripped == "" else stripped


def _stripped_upper(value: object) -> object:
    return value.strip().upper() if isinstance(value, str) else value


def _stripped_lower(value: object) -> object:
    return value.strip().lower() if isinstance(value, str) else value


#: Text that has to be there. Surrounding spaces are removed first, so a variable holding
#: only spaces is as missing as one that was never set.
RequiredText = Annotated[str, BeforeValidator(_stripped), Field(min_length=1)]

#: The same, for a value that must never be printed. A SecretStr shows as asterisks in a
#: repr, so logging the settings object, or a traceback that holds it, cannot leak it.
RequiredSecret = Annotated[SecretStr, BeforeValidator(_stripped), Field(min_length=1)]

#: Text that is needed only by some providers. Blank counts as absent, so a variable left empty
#: in .env for the provider that is not in use reads as "not set" rather than as a value - and so
#: does one holding nothing but spaces, which is a likelier typo than an empty one.
OptionalText = Annotated[str | None, BeforeValidator(_stripped_or_absent)]

#: The same, for a value that must never be printed.
OptionalSecret = Annotated[SecretStr | None, BeforeValidator(_stripped_or_absent)]


class Settings(BaseSettings):
    """The settings of one running service. Read once and never changed afterwards."""

    model_config = SettingsConfigDict(
        # Real environment variables first; a .env file beside the service or in the
        # repository root is a convenience for working on a laptop. A container has no such
        # file and is configured entirely by its environment.
        env_file=(".env", "../.env"),
        env_file_encoding="utf-8",
        # An empty value is no value, exactly as the backend treats a blank setting.
        env_ignore_empty=True,
        # The repository's .env configures the backend too, so most of what it holds means
        # nothing here. Refusing to start over a variable meant for somebody else would be
        # unhelpful and wrong.
        extra="ignore",
        frozen=True,
    )

    database_url: RequiredText
    internal_token: RequiredSecret
    backend_url: RequiredText
    log_level: Annotated[LogLevel, BeforeValidator(_stripped_upper)] = "INFO"

    # The fake provider by default, so a service started with no AI configuration at all still
    # comes up and answers. What it must never do is pretend to be talking to a model, which is
    # why /health and /v1/meta both say which provider is in use.
    llm_provider: Annotated[ProviderName, BeforeValidator(_stripped_lower)] = "fake"

    # No model name has a default. Which Gemini models are free changes, and a name written into
    # the code would make a change of model a release. Required only when that provider is
    # chosen, which is checked in load_settings.
    gemini_api_key: OptionalSecret = None
    gemini_chat_model: OptionalText = None
    gemini_embed_model: OptionalText = None

    ollama_base_url: OptionalText = None
    ollama_chat_model: OptionalText = None
    ollama_embed_model: OptionalText = None


class SettingsError(RuntimeError):
    """Raised when the service cannot be configured from its environment.

    Carries the variable names rather than one block of text, so that a caller can report
    them however it likes. The values themselves are deliberately not kept.
    """

    def __init__(self, missing: Sequence[str], unusable: Sequence[str]) -> None:
        self.missing = list(missing)
        self.unusable = list(unusable)
        super().__init__(describe(self.missing, self.unusable))


def describe(missing: Sequence[str], unusable: Sequence[str]) -> str:
    """One message naming every variable that needs attention, and what each one is for."""
    parts: list[str] = []
    if missing:
        parts.append(
            _paragraph(
                "A required setting is missing."
                if len(missing) == 1
                else f"{len(missing)} required settings are missing.",
                missing,
            )
        )
    if unusable:
        parts.append(
            _paragraph(
                "A setting has a value this service cannot use."
                if len(unusable) == 1
                else f"{len(unusable)} settings have values this service cannot use.",
                unusable,
            )
        )
    return "\n".join(parts)


def _paragraph(headline: str, names: Sequence[str]) -> str:
    lines = [headline]
    lines.extend(f"    {WHAT_EACH_SETTING_IS_FOR.get(name, name)}" for name in names)
    return "\n".join(lines)


def load_settings(**overrides: object) -> Settings:
    """Read the settings, or raise :class:`SettingsError` naming what is wrong.

    :param overrides: passed straight to :class:`Settings`, which is how a test supplies its
        own values and switches the .env files off with ``_env_file=None``.
    """
    try:
        settings = Settings(**overrides)  # type: ignore[arg-type]
    except ValidationError as error:
        # "from None" on purpose: pydantic's own message repeats the value it rejected, and
        # that value may be a secret. Only the variable names survive into the new error.
        raise _as_settings_error(error) from None
    missing = _what_the_chosen_provider_is_missing(settings)
    if missing:
        raise SettingsError(missing, [])
    return settings


def _what_the_chosen_provider_is_missing(settings: Settings) -> list[str]:
    """The variables the chosen provider needs and does not have.

    Checked here rather than inside the model because a check on the whole model carries no
    field name, and this message is worth nothing unless it names the variable to set.
    """
    return [
        name
        for name in WHAT_EACH_PROVIDER_NEEDS[settings.llm_provider]
        if getattr(settings, name.lower()) is None
    ]


def _as_settings_error(error: ValidationError) -> SettingsError:
    missing: list[str] = []
    unusable: list[str] = []
    # include_input=False keeps the rejected values out of the details as well, not only out
    # of the message built below.
    for detail in error.errors(include_url=False, include_input=False):
        # An error from a check on the whole model carries no field name. It is still a
        # setting the service cannot use, and must not turn into an IndexError in the very
        # code whose job is to explain what to set.
        location = detail["loc"]
        name = str(location[0]).upper() if location else "the settings as a whole"
        # A blank value reaches validation as a value that is too short, which means the same
        # thing to the person reading the message: the variable is not set. Both spellings are
        # listed because the constraint reports "too_short" behind a BeforeValidator and
        # "string_too_short" without one.
        if detail["type"] in {"missing", "too_short", "string_too_short"}:
            missing.append(name)
        else:
            unusable.append(name)
    return SettingsError(missing, unusable)
