package io.github.viveksadhu9725.helpdesk.settings;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.viveksadhu9725.helpdesk.RepositoryTest;

/** Migration V7: settings start empty (defaults live in code) and only known keys are accepted. */
@RepositoryTest
class AppSettingsSchemaTest {

	@Autowired
	private JdbcTemplate jdbc;

	@Test
	void noSettingIsStoredUntilAnAdminChangesOne() {
		assertThat(jdbc.queryForObject("select count(*) from app_settings", Long.class)).isZero();
	}

	@Test
	void aKnownKeyCanBeStoredWithoutAnAuthor() {
		jdbc.update("insert into app_settings (key, value, updated_at) values ('ticket.auto_close_days', '5', now())");

		assertThat(jdbc.queryForObject("select value from app_settings where key = 'ticket.auto_close_days'",
				String.class))
			.isEqualTo("5");
	}

	@ParameterizedTest
	@EnumSource(SettingKey.class)
	void everySettingKeyInTheCodeIsAcceptedByTheDatabase(SettingKey key) {
		jdbc.update("insert into app_settings (key, value, updated_at) values (?, ?, now())", key.key(),
				key.defaultValue());

		assertThat(jdbc.queryForObject("select count(*) from app_settings where key = ?", Long.class, key.key()))
			.isEqualTo(1);
	}

	@Test
	void unknownKeysAreRefused() {
		assertThatExceptionOfType(DataIntegrityViolationException.class).isThrownBy(() -> jdbc
			.update("insert into app_settings (key, value, updated_at) values ('ticket.colour', 'red', now())"));
	}

	@Test
	void theAuthorMustBeAnExistingUser() {
		assertThatExceptionOfType(DataIntegrityViolationException.class).isThrownBy(() -> jdbc.update(
				"insert into app_settings (key, value, updated_at, updated_by) values ('ticket.auto_close_days', '5', now(), -1)"));
	}

}
