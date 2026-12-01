package io.github.viveksadhu9725.helpdesk.sla;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.viveksadhu9725.helpdesk.RepositoryTest;

/** Migration V6: one seeded SLA policy per priority, and the rules the database enforces. */
@RepositoryTest
class SlaPolicySchemaTest {

	@Autowired
	private JdbcTemplate jdbc;

	@Test
	void everyPriorityHasItsDefaultPolicy() {
		List<String> rows = jdbc.queryForList(
				"select priority || ' ' || first_response_minutes || '/' || resolution_minutes from sla_policies"
						+ " order by first_response_minutes",
				String.class);

		assertThat(rows).containsExactly("URGENT 30/240", "HIGH 120/1440", "MEDIUM 480/4320", "LOW 1440/7200");
	}

	@Test
	void everyPriorityInTheCodeHasExactlyOnePolicyRow() {
		List<String> stored = jdbc.queryForList("select priority from sla_policies", String.class);

		assertThat(stored).containsExactlyInAnyOrder(
				Arrays.stream(Priority.values()).map(Priority::name).toArray(String[]::new));
	}

	@Test
	void aPriorityCanHaveOnlyOnePolicy() {
		assertThatExceptionOfType(DataIntegrityViolationException.class).isThrownBy(
				() -> jdbc.update("insert into sla_policies values ('HIGH', 10, 20, now())"));
	}

	@Test
	void unknownPrioritiesAreRefused() {
		assertThatExceptionOfType(DataIntegrityViolationException.class).isThrownBy(
				() -> jdbc.update("insert into sla_policies values ('CRITICAL', 10, 20, now())"));
	}

	@ParameterizedTest
	@CsvSource({ "0, 240", "-5, 240", "240, 240", "300, 240", "30, 86401" })
	void timesMustBePositiveOrderedAndAtMostSixtyDays(int firstResponse, int resolution) {
		assertThatExceptionOfType(DataIntegrityViolationException.class).isThrownBy(() -> jdbc.update(
				"update sla_policies set first_response_minutes = ?, resolution_minutes = ? where priority = 'LOW'",
				firstResponse, resolution));
	}

}
