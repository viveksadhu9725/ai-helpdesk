"""The service reads its settings from the environment and refuses to start without them."""

import pytest
from pydantic import ValidationError

from app.settings import Settings, SettingsError, load_settings

REQUIRED = {
    "DATABASE_URL": "postgresql://helpdesk:helpdesk@localhost:5432/helpdesk",
    "INTERNAL_TOKEN": "a-token-nobody-else-knows",
    "BACKEND_URL": "http://localhost:8080",
}


def set_environment(monkeypatch: pytest.MonkeyPatch, **values: str) -> None:
    """Replace the whole relevant environment, so a developer's own values cannot leak in."""
    for name in (*REQUIRED, "LOG_LEVEL"):
        monkeypatch.delenv(name, raising=False)
    for name, value in values.items():
        monkeypatch.setenv(name, value)


def test_every_setting_is_read_from_the_environment(monkeypatch: pytest.MonkeyPatch) -> None:
    set_environment(monkeypatch, **REQUIRED, LOG_LEVEL="DEBUG")

    settings = load_settings(_env_file=None)

    assert settings.database_url == REQUIRED["DATABASE_URL"]
    assert settings.internal_token.get_secret_value() == REQUIRED["INTERNAL_TOKEN"]
    assert settings.backend_url == REQUIRED["BACKEND_URL"]
    assert settings.log_level == "DEBUG"


def test_the_log_level_defaults_to_info(monkeypatch: pytest.MonkeyPatch) -> None:
    set_environment(monkeypatch, **REQUIRED)

    assert load_settings(_env_file=None).log_level == "INFO"


def test_the_log_level_may_be_written_in_any_case(monkeypatch: pytest.MonkeyPatch) -> None:
    set_environment(monkeypatch, **REQUIRED, LOG_LEVEL="warning")

    assert load_settings(_env_file=None).log_level == "WARNING"


def test_missing_settings_stop_the_start_and_every_one_is_named(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    set_environment(monkeypatch)

    with pytest.raises(SettingsError) as raised:
        load_settings(_env_file=None)

    message = str(raised.value)
    assert raised.value.missing == ["DATABASE_URL", "INTERNAL_TOKEN", "BACKEND_URL"]
    for name in REQUIRED:
        assert name in message
    assert "3 required settings are missing" in message


def test_a_blank_required_setting_counts_as_missing(monkeypatch: pytest.MonkeyPatch) -> None:
    set_environment(monkeypatch, **{**REQUIRED, "INTERNAL_TOKEN": "   "})

    with pytest.raises(SettingsError) as raised:
        load_settings(_env_file=None)

    assert raised.value.missing == ["INTERNAL_TOKEN"]


def test_an_empty_required_setting_counts_as_missing(monkeypatch: pytest.MonkeyPatch) -> None:
    set_environment(monkeypatch, **{**REQUIRED, "DATABASE_URL": ""})

    with pytest.raises(SettingsError) as raised:
        load_settings(_env_file=None)

    assert raised.value.missing == ["DATABASE_URL"]


def test_a_value_the_service_cannot_use_is_reported_without_repeating_it(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    set_environment(monkeypatch, **REQUIRED, LOG_LEVEL="chatty")

    with pytest.raises(SettingsError) as raised:
        load_settings(_env_file=None)

    message = str(raised.value)
    assert raised.value.unusable == ["LOG_LEVEL"]
    assert "LOG_LEVEL" in message
    # The message is written into a log that other people read. A rejected value may be a
    # mistyped secret, so it is named but never quoted.
    assert "chatty" not in message


def test_a_secret_is_never_part_of_the_message(monkeypatch: pytest.MonkeyPatch) -> None:
    set_environment(monkeypatch, **{**REQUIRED, "INTERNAL_TOKEN": ""}, LOG_LEVEL="chatty")

    with pytest.raises(SettingsError) as raised:
        load_settings(_env_file=None)

    assert REQUIRED["DATABASE_URL"] not in str(raised.value)


def test_variables_this_service_does_not_know_are_ignored(monkeypatch: pytest.MonkeyPatch) -> None:
    # The repository's .env configures the backend as well, so it holds many variables that
    # mean nothing here. Rejecting them would make the service refuse to start beside it.
    set_environment(monkeypatch, **REQUIRED)
    monkeypatch.setenv("JWT_SECRET", "a-backend-setting")

    assert (
        load_settings(_env_file=None).internal_token.get_secret_value()
        == REQUIRED["INTERNAL_TOKEN"]
    )


def test_the_settings_object_cannot_be_changed_after_it_is_read(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    set_environment(monkeypatch, **REQUIRED)
    settings = load_settings(_env_file=None)

    with pytest.raises(ValidationError):
        settings.internal_token = "something-else"


def test_settings_can_be_built_directly_in_a_test(monkeypatch: pytest.MonkeyPatch) -> None:
    # Tests build their own settings instead of depending on the machine they run on.
    set_environment(monkeypatch)

    settings = Settings(_env_file=None, **{key.lower(): value for key, value in REQUIRED.items()})

    assert settings.backend_url == REQUIRED["BACKEND_URL"]


def test_the_shared_secret_is_not_printed_with_the_settings(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    # Anything that prints the settings - a debug log, a traceback, a test report - would
    # otherwise carry the secret that the whole protection rests on.
    set_environment(monkeypatch, **REQUIRED)

    settings = load_settings(_env_file=None)

    assert REQUIRED["INTERNAL_TOKEN"] not in repr(settings)
    assert REQUIRED["INTERNAL_TOKEN"] not in str(settings.internal_token)
    assert settings.internal_token.get_secret_value() == REQUIRED["INTERNAL_TOKEN"]
