"""Which provider this service is running with, built once from the settings."""

import logging

from app.llm.base import LLMProvider
from app.llm.fake import FakeProvider
from app.llm.gemini import GeminiProvider
from app.llm.ollama import OllamaProvider
from app.settings import Settings

logger = logging.getLogger(__name__)


def build_provider(settings: Settings) -> LLMProvider:
    """The provider named by `LLM_PROVIDER`.

    An unknown name never reaches here: it is refused when the settings are read, which is
    before anything is built and before the service starts answering.

    :raises ValueError: the chosen provider's settings are missing. `load_settings` refuses that
        long before here, so reaching it means the two checks have drifted apart - which is
        worth a clear failure rather than a provider that breaks on its first real call.
    """
    if settings.llm_provider == "gemini":
        return GeminiProvider(
            api_key=_required(settings.gemini_api_key, "GEMINI_API_KEY").get_secret_value(),
            chat_model=_required(settings.gemini_chat_model, "GEMINI_CHAT_MODEL"),
            embedding_model=_required(settings.gemini_embed_model, "GEMINI_EMBED_MODEL"),
        )
    if settings.llm_provider == "ollama":
        return OllamaProvider(
            base_url=_required(settings.ollama_base_url, "OLLAMA_BASE_URL"),
            chat_model=_required(settings.ollama_chat_model, "OLLAMA_CHAT_MODEL"),
            embedding_model=_required(settings.ollama_embed_model, "OLLAMA_EMBED_MODEL"),
        )
    # Nothing is reached and nothing is invented. A deployment running on this answers every
    # AI feature from a script, which is why the provider's name is in /health and /v1/meta.
    logger.warning(
        "The fake language-model provider is in use: every AI answer comes from a script. "
        "Set LLM_PROVIDER to use a real one."
    )
    return FakeProvider()


def _required[T](value: T | None, name: str) -> T:
    if value is None:
        raise ValueError(
            f"{name} has no value, and the {name.split('_')[0].lower()} provider "
            f"cannot be built without it"
        )
    return value
