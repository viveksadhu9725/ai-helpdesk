"""Which provider the service uses, and what it refuses to start without.

The same rule as every other setting (D86): a service that starts half-configured fails later
and somewhere else, so it stops at startup instead, naming the variable and what it is for.
"""

import pytest

from app.llm.base import LLMProvider
from app.llm.fake import FakeProvider
from app.llm.gemini import GeminiProvider
from app.llm.ollama import OllamaProvider
from app.llm.provider import build_provider
from app.settings import Settings, SettingsError, load_settings

BASE = {
    "DATABASE_URL": "postgresql://helpdesk:helpdesk@localhost:5432/helpdesk",
    "INTERNAL_TOKEN": "a-token-nobody-else-knows",
    "BACKEND_URL": "http://localhost:8080",
}
GEMINI = {
    "LLM_PROVIDER": "gemini",
    "GEMINI_API_KEY": "not-a-real-key",
    "GEMINI_CHAT_MODEL": "gemini-3.5-flash-lite",
    "GEMINI_EMBED_MODEL": "gemini-embedding-2",
}
OLLAMA = {
    "LLM_PROVIDER": "ollama",
    "OLLAMA_BASE_URL": "http://localhost:11434",
    "OLLAMA_CHAT_MODEL": "llama3.2:3b",
    "OLLAMA_EMBED_MODEL": "nomic-embed-text",
}
EVERY_VARIABLE = (*BASE, "LOG_LEVEL", *GEMINI, *OLLAMA)


def set_environment(monkeypatch: pytest.MonkeyPatch, **values: str) -> None:
    """Replace the whole relevant environment, so a developer's own values cannot leak in."""
    for name in EVERY_VARIABLE:
        monkeypatch.delenv(name, raising=False)
    for name, value in values.items():
        monkeypatch.setenv(name, value)


def test_the_provider_defaults_to_the_one_that_needs_nothing(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    # A service started with no AI configuration at all should still come up and answer; what
    # it must not do is pretend to be talking to a model.
    set_environment(monkeypatch, **BASE)

    assert load_settings(_env_file=None).llm_provider == "fake"


def test_a_provider_the_service_does_not_have_stops_the_start(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    set_environment(monkeypatch, **BASE, LLM_PROVIDER="openai")

    with pytest.raises(SettingsError) as raised:
        load_settings(_env_file=None)

    message = str(raised.value)
    assert raised.value.unusable == ["LLM_PROVIDER"]
    assert "LLM_PROVIDER" in message
    # The message has to say what to put there, not only that this is wrong.
    for valid in ("gemini", "ollama", "fake"):
        assert valid in message
    # A rejected value is never quoted back, in case it was a mistyped secret.
    assert "openai" not in message


def test_the_provider_may_be_written_in_any_case(monkeypatch: pytest.MonkeyPatch) -> None:
    set_environment(monkeypatch, **{**GEMINI, "LLM_PROVIDER": "Gemini"}, **BASE)

    assert load_settings(_env_file=None).llm_provider == "gemini"


def test_gemini_needs_a_key_and_two_model_names(monkeypatch: pytest.MonkeyPatch) -> None:
    # No model name is written into the code: which models are free changes, and a change of
    # model has to be a change of environment rather than a release.
    set_environment(monkeypatch, **BASE, LLM_PROVIDER="gemini")

    with pytest.raises(SettingsError) as raised:
        load_settings(_env_file=None)

    assert raised.value.missing == ["GEMINI_API_KEY", "GEMINI_CHAT_MODEL", "GEMINI_EMBED_MODEL"]
    assert "GEMINI_API_KEY" in str(raised.value)


@pytest.mark.parametrize("missing", list(GEMINI.keys() - {"LLM_PROVIDER"}))
def test_each_gemini_setting_on_its_own_is_enough_to_stop_the_start(
    monkeypatch: pytest.MonkeyPatch, missing: str
) -> None:
    given = {**BASE, **GEMINI}
    del given[missing]
    set_environment(monkeypatch, **given)

    with pytest.raises(SettingsError) as raised:
        load_settings(_env_file=None)

    assert raised.value.missing == [missing]


def test_ollama_needs_an_address_and_two_model_names(monkeypatch: pytest.MonkeyPatch) -> None:
    set_environment(monkeypatch, **BASE, LLM_PROVIDER="ollama")

    with pytest.raises(SettingsError) as raised:
        load_settings(_env_file=None)

    assert raised.value.missing == [
        "OLLAMA_BASE_URL",
        "OLLAMA_CHAT_MODEL",
        "OLLAMA_EMBED_MODEL",
    ]


def test_a_provider_that_is_not_in_use_needs_nothing(monkeypatch: pytest.MonkeyPatch) -> None:
    # With Gemini configured, an empty OLLAMA_CHAT_MODEL in .env is not a problem: nothing is
    # going to read it. Only what the chosen provider needs is required.
    set_environment(monkeypatch, **BASE, **GEMINI)

    assert load_settings(_env_file=None).llm_provider == "gemini"


def test_the_fake_provider_needs_nothing_either(monkeypatch: pytest.MonkeyPatch) -> None:
    set_environment(monkeypatch, **BASE, LLM_PROVIDER="fake")

    assert load_settings(_env_file=None).llm_provider == "fake"


def test_the_gemini_key_is_never_part_of_a_message(monkeypatch: pytest.MonkeyPatch) -> None:
    set_environment(monkeypatch, **BASE, **{**GEMINI, "GEMINI_CHAT_MODEL": ""})

    with pytest.raises(SettingsError) as raised:
        load_settings(_env_file=None)

    assert GEMINI["GEMINI_API_KEY"] not in str(raised.value)


def settings_for(**values: str) -> Settings:
    return Settings(
        _env_file=None,
        **{key.lower(): value for key, value in {**BASE, **values}.items()},  # type: ignore[arg-type]
    )


def test_the_chosen_provider_is_the_one_that_gets_built() -> None:
    assert isinstance(build_provider(settings_for(**GEMINI)), GeminiProvider)
    assert isinstance(build_provider(settings_for(**OLLAMA)), OllamaProvider)
    assert isinstance(build_provider(settings_for(LLM_PROVIDER="fake")), FakeProvider)


def test_whatever_is_built_keeps_the_protocol() -> None:
    for settings in (settings_for(**GEMINI), settings_for(**OLLAMA), settings_for()):
        assert isinstance(build_provider(settings), LLMProvider)


def test_the_models_it_is_built_with_are_the_ones_from_the_environment() -> None:
    provider = build_provider(settings_for(**GEMINI))

    assert provider.chat_model == GEMINI["GEMINI_CHAT_MODEL"]
    assert provider.embedding_model == GEMINI["GEMINI_EMBED_MODEL"]


def test_building_gemini_without_a_key_is_a_mistake_here_not_in_the_environment() -> None:
    # load_settings refuses this long before here, so reaching it means the two checks have
    # drifted apart. A clear failure beats a provider that fails on its first real call.
    with pytest.raises(ValueError, match="GEMINI_API_KEY"):
        build_provider(settings_for(LLM_PROVIDER="gemini"))


def test_a_model_name_of_nothing_but_spaces_counts_as_missing(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    # A trailing space in .env is one keystroke. Without this the service starts, reports
    # healthy, advertises an empty model name in /v1/meta, and fails every call at the provider
    # - and the row that would explain it is refused by the table's own non-blank check and
    # then dropped, because recording a call may never break one.
    set_environment(monkeypatch, **BASE, **{**GEMINI, "GEMINI_CHAT_MODEL": "   "})

    with pytest.raises(SettingsError) as raised:
        load_settings(_env_file=None)

    assert raised.value.missing == ["GEMINI_CHAT_MODEL"]


def test_a_key_of_nothing_but_spaces_counts_as_missing(monkeypatch: pytest.MonkeyPatch) -> None:
    # Otherwise the start dies with a traceback from inside the SDK, which is the one outcome
    # the whole settings module exists to prevent.
    set_environment(monkeypatch, **BASE, **{**GEMINI, "GEMINI_API_KEY": " "})

    with pytest.raises(SettingsError) as raised:
        load_settings(_env_file=None)

    assert raised.value.missing == ["GEMINI_API_KEY"]


def test_an_ollama_address_of_nothing_but_spaces_counts_as_missing(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    set_environment(monkeypatch, **BASE, **{**OLLAMA, "OLLAMA_BASE_URL": "\t "})

    with pytest.raises(SettingsError) as raised:
        load_settings(_env_file=None)

    assert raised.value.missing == ["OLLAMA_BASE_URL"]
