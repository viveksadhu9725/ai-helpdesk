package io.github.viveksadhu9725.helpdesk.ticket;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import io.github.viveksadhu9725.helpdesk.IntegrationTest;

/**
 * Migration V15 on a database that already has tickets with impossible times. The shared test database is
 * past that migration, so this uses a second database in the same container.
 */
@IntegrationTest
class TicketTimesMigrationTest {

	private static final Instant CREATED = Instant.parse("2026-12-08T09:00:00Z");

	private static final Instant ANSWERED = CREATED.plusSeconds(600);

	private static final Instant RESOLVED = CREATED.plusSeconds(3600);

	private static final Instant CLOSED = CREATED.plusSeconds(7200);

	/** As the rows were: moved back by hand to a time before the ticket existed. */
	private static final Instant TOO_EARLY = CREATED.minusSeconds(40 * 86_400);

	@Autowired
	private JdbcTemplate sharedDatabase;

	@Autowired
	private JdbcConnectionDetails connection;

	@Test
	void impossibleTimesAreRepairedFromTheHistory() {
		DriverManagerDataSource database = newDatabase();
		migrate(database, "14");
		JdbcTemplate jdbc = new JdbcTemplate(database);
		jdbc.update("""
				insert into users (id, email, password_hash, full_name, role, created_at, updated_at)
				overriding system value values
				(1, 'asha@example.com', 'hash', 'Asha', 'CUSTOMER', now(), now()),
				(2, 'ravi@example.com', 'hash', 'Ravi', 'AGENT', now(), now())""");
		long withHistory = ticket(jdbc, TOO_EARLY, TOO_EARLY, TOO_EARLY);
		event(jdbc, withHistory, 1L, "CUSTOMER", "COMMENTED", "PUBLIC", CREATED.plusSeconds(60));
		event(jdbc, withHistory, 2L, "AGENT", "COMMENTED", "INTERNAL", CREATED.plusSeconds(120));
		event(jdbc, withHistory, 2L, "AGENT", "COMMENTED", "PUBLIC", ANSWERED);
		event(jdbc, withHistory, 2L, "AGENT", "STATUS_CHANGED", "RESOLVED", RESOLVED.minusSeconds(900));
		event(jdbc, withHistory, 2L, "AGENT", "STATUS_CHANGED", "RESOLVED", RESOLVED);
		event(jdbc, withHistory, null, null, "STATUS_CHANGED", "CLOSED", CLOSED);
		long withoutHistory = ticket(jdbc, TOO_EARLY, TOO_EARLY, TOO_EARLY);
		long correct = ticket(jdbc, ANSWERED, RESOLVED, null);

		migrate(database, "15");

		assertThat(times(jdbc, withHistory)).containsEntry("first_responded_at", Timestamp.from(ANSWERED))
			.containsEntry("resolved_at", Timestamp.from(RESOLVED))
			.containsEntry("closed_at", Timestamp.from(CLOSED));
		assertThat(times(jdbc, withoutHistory).values()).containsOnly(Timestamp.from(CREATED));
		assertThat(times(jdbc, correct)).containsEntry("first_responded_at", Timestamp.from(ANSWERED))
			.containsEntry("resolved_at", Timestamp.from(RESOLVED))
			.containsEntry("closed_at", null);
	}

	private DriverManagerDataSource newDatabase() {
		String name = "migration_" + UUID.randomUUID().toString().replace("-", "");
		sharedDatabase.execute("create database " + name);
		String url = connection.getJdbcUrl().replaceFirst("(jdbc:postgresql://[^/]+/)[^?]+", "$1" + name);
		return new DriverManagerDataSource(url, connection.getUsername(), connection.getPassword());
	}

	private static void migrate(DriverManagerDataSource database, String version) {
		Flyway.configure().dataSource(database).locations("classpath:db/migration").target(version).load().migrate();
	}

	private static long ticket(JdbcTemplate jdbc, Instant firstRespondedAt, Instant resolvedAt, Instant closedAt) {
		return jdbc.queryForObject("""
				insert into tickets (title, description, customer_id, created_at, updated_at, first_response_due_at,
				  resolution_due_at, first_responded_at, resolved_at, closed_at)
				values ('Wi-Fi is down', 'No network since morning.', 1, ?, now(), now(), now(), ?, ?, ?)
				returning id""", Long.class, Timestamp.from(CREATED), Timestamp.from(firstRespondedAt),
				Timestamp.from(resolvedAt), closedAt == null ? null : Timestamp.from(closedAt));
	}

	private static void event(JdbcTemplate jdbc, long ticketId, Long actorId, String role, String type, String newValue,
			Instant at) {
		jdbc.update("""
				insert into ticket_events (ticket_id, actor_id, actor_role, type, new_value, created_at)
				values (?, ?, ?, ?, ?, ?)""", ticketId, actorId, role, type, newValue, Timestamp.from(at));
	}

	private static Map<String, Object> times(JdbcTemplate jdbc, long ticketId) {
		return jdbc.queryForMap("select first_responded_at, resolved_at, closed_at from tickets where id = ?", ticketId);
	}

}
