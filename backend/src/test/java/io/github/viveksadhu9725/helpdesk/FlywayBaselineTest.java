package io.github.viveksadhu9725.helpdesk;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;

@IntegrationTest
class FlywayBaselineTest {

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@Test
	void baselineMigrationInstallsVectorExtension() {
		Integer count = jdbcTemplate.queryForObject(
				"SELECT count(*) FROM pg_extension WHERE extname = 'vector'", Integer.class);

		assertThat(count).isEqualTo(1);
	}

	/**
	 * Trigram search, from V9. Together with the two above this is everything the migrations ask a
	 * fresh database for beyond plain tables, and all three need a role that is allowed to add an
	 * extension and a schema. On a hosted database that is what the owner role it hands you can do.
	 */
	@Test
	void theSearchIndexesInstallTheTrigramExtension() {
		Integer count = jdbcTemplate.queryForObject(
				"SELECT count(*) FROM pg_extension WHERE extname = 'pg_trgm'", Integer.class);

		assertThat(count).isEqualTo(1);
	}

	@Test
	void baselineMigrationCreatesAiSchema() {
		Integer count = jdbcTemplate.queryForObject(
				"SELECT count(*) FROM information_schema.schemata WHERE schema_name = 'ai'", Integer.class);

		assertThat(count).isEqualTo(1);
	}

	@Test
	void baselineMigrationIsRecordedInFlywayHistory() {
		Boolean success = jdbcTemplate.queryForObject(
				"SELECT success FROM flyway_schema_history WHERE version = '1'", Boolean.class);

		assertThat(success).isTrue();
	}

	/** The driver's default is to wait forever, which would silently stop a job. */
	@Test
	void aQueryWithoutAnAnswerFailsAfterFiveMinutes() {
		Integer millis = jdbcTemplate.execute((ConnectionCallback<Integer>) Connection::getNetworkTimeout);

		assertThat(millis).isEqualTo(300_000);
	}

}
