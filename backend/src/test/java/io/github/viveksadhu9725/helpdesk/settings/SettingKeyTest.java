package io.github.viveksadhu9725.helpdesk.settings;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class SettingKeyTest {

	@Test
	void keysAreFoundByTheirNameOnly() {
		assertThat(SettingKey.fromKey("ticket.auto_close_days")).contains(SettingKey.AUTO_CLOSE_DAYS);
		assertThat(SettingKey.fromKey("ai.auto_apply_classification")).contains(SettingKey.AUTO_APPLY_CLASSIFICATION);
		assertThat(SettingKey.fromKey("ticket.reopen_window_days")).contains(SettingKey.REOPEN_WINDOW_DAYS);
		assertThat(SettingKey.fromKey("AUTO_CLOSE_DAYS")).isEmpty();
		assertThat(SettingKey.fromKey("ticket.colour")).isEmpty();
		assertThat(SettingKey.fromKey(null)).isEmpty();
	}

	@Test
	void theDefaultsAreTheDocumentedOnes() {
		assertThat(SettingKey.AUTO_APPLY_CLASSIFICATION.defaultValue()).isEqualTo("false");
		assertThat(SettingKey.AUTO_CLOSE_DAYS.defaultValue()).isEqualTo("3");
		assertThat(SettingKey.REOPEN_WINDOW_DAYS.defaultValue()).isEqualTo("7");
	}

	@ParameterizedTest
	@EnumSource(SettingKey.class)
	void everyDefaultPassesItsOwnValidation(SettingKey key) {
		assertThat(key.violation(key.defaultValue())).isEmpty();
		assertThat(key.canonical(key.defaultValue())).isEqualTo(key.defaultValue());
	}

	@ParameterizedTest
	@CsvSource({ "true, true", "FALSE, false", "' True ', true" })
	void booleansAcceptTrueOrFalseInAnyCase(String raw, String canonical) {
		assertThat(SettingKey.AUTO_APPLY_CLASSIFICATION.violation(raw)).isEmpty();
		assertThat(SettingKey.AUTO_APPLY_CLASSIFICATION.canonical(raw)).isEqualTo(canonical);
		assertThat(SettingKey.AUTO_APPLY_CLASSIFICATION.typedValue(canonical)).isEqualTo(Boolean.valueOf(canonical));
	}

	@ParameterizedTest
	@ValueSource(strings = { "yes", "1", "", " ", "truee" })
	void booleansRefuseAnythingElse(String raw) {
		assertThat(SettingKey.AUTO_APPLY_CLASSIFICATION.violation(raw)).contains("Must be true or false.");
	}

	@ParameterizedTest
	@CsvSource({ "1, 1", "30, 30", "' 05 ', 5" })
	void integersAcceptWholeNumbersInRange(String raw, String canonical) {
		assertThat(SettingKey.AUTO_CLOSE_DAYS.violation(raw)).isEmpty();
		assertThat(SettingKey.AUTO_CLOSE_DAYS.canonical(raw)).isEqualTo(canonical);
		assertThat(SettingKey.AUTO_CLOSE_DAYS.typedValue(canonical)).isEqualTo(Integer.valueOf(canonical));
	}

	@ParameterizedTest
	@ValueSource(strings = { "0", "31", "-1", "99999999999" })
	void integersRefuseValuesOutOfRange(String raw) {
		assertThat(SettingKey.REOPEN_WINDOW_DAYS.violation(raw)).contains("Must be between 1 and 30.");
	}

	@ParameterizedTest
	@ValueSource(strings = { "abc", "3.5", "", "1e2", "true" })
	void integersRefuseValuesThatAreNotWholeNumbers(String raw) {
		assertThat(SettingKey.AUTO_CLOSE_DAYS.violation(raw)).contains("Must be a whole number.");
	}

}
