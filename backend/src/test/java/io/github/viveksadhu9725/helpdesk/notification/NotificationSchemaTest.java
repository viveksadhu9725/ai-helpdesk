package io.github.viveksadhu9725.helpdesk.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.viveksadhu9725.helpdesk.RepositoryTest;

/** Migration V13: what the database enforces on notifications. Every test starts from a valid row. */
@RepositoryTest
class NotificationSchemaTest {

	private static final Timestamp AT = Timestamp.from(Instant.parse("2026-12-08T10:00:00Z"));

	@Autowired
	private JdbcTemplate jdbc;

	private long userId;

	private long ticketId;

	@BeforeEach
	void aUserWithATicket() {
		userId = jdbc.queryForObject("""
				insert into users (email, password_hash, full_name, role, created_at, updated_at)
				values (?, 'hash', 'Asha', 'CUSTOMER', now(), now()) returning id""", Long.class,
				"notified-" + UUID.randomUUID() + "@example.com");
		ticketId = jdbc.queryForObject("""
				insert into tickets (title, description, customer_id, first_response_due_at, resolution_due_at,
				created_at, updated_at) values ('Wi-Fi is down', 'No network since morning.', ?, now(), now(), now(),
				now()) returning id""", Long.class, userId);
	}

	/** Also fails when a type is added in Java but not in the database. */
	@ParameterizedTest
	@EnumSource(NotificationType.class)
	void everyTypeOfTheApplicationIsAccepted(NotificationType type) {
		assertThat(insert(Map.of("type", type.name()))).isPositive();
	}

	@Test
	void unknownTypesAreRefused() {
		assertRefused(Map.of("type", "PARTY"), "notifications_type_check");
	}

	@Test
	void aMessageHasOneTo300Characters() {
		assertThat(insert(Map.of("message", "x".repeat(300)))).isPositive();
		assertRefused(Map.of("message", "x".repeat(301)), "character varying(300)");
		assertRefused(Map.of("message", " "), "notifications_message_check");
	}

	@Test
	void theSameFactIsStoredOnceForEachPerson() {
		insert(Map.of());

		assertRefused(Map.of(), "notifications_fact_key");
		assertThat(insert(Map.of("type", "TICKET_RESOLVED"))).isPositive();
		assertThat(insert(Map.of("created_at", Timestamp.from(AT.toInstant().plusSeconds(1))))).isPositive();
	}

	@Test
	void aNotificationCanBeAboutNoTicket() {
		Map<String, Object> noTicket = new HashMap<>();
		noTicket.put("ticket_id", null);

		assertThat(insert(noTicket)).isPositive();
	}

	@Test
	void notificationsGoWithTheirTicket() {
		long id = insert(Map.of());

		jdbc.update("delete from tickets where id = ?", ticketId);

		assertThat(exists(id)).isFalse();
	}

	@Test
	void notificationsGoWithTheirUser() {
		Map<String, Object> noTicket = new HashMap<>();
		noTicket.put("ticket_id", null);
		long id = insert(noTicket);
		jdbc.update("delete from tickets where id = ?", ticketId);

		jdbc.update("delete from users where id = ?", userId);

		assertThat(exists(id)).isFalse();
	}

	@Test
	void theUnreadOnesHaveAnIndexInReadingOrder() {
		assertThat(jdbc.queryForObject("select indexdef from pg_indexes where indexname = "
				+ "'notifications_user_id_read_at_created_at_idx'", String.class))
			.endsWith("(user_id, read_at, created_at DESC, id DESC)");
	}

	private boolean exists(long id) {
		return jdbc.queryForObject("select count(*) from notifications where id = ?", Long.class, id) > 0;
	}

	private void assertRefused(Map<String, Object> changed, String reason) {
		// In a savepoint of its own: PostgreSQL refuses everything after an error in a transaction.
		jdbc.execute("savepoint before_the_error");
		assertThatExceptionOfType(DataIntegrityViolationException.class).isThrownBy(() -> insert(changed))
			.withMessageContaining(reason);
		jdbc.execute("rollback to savepoint before_the_error");
	}

	/** Inserts a valid notification with the given columns replaced, and returns its id. */
	private long insert(Map<String, Object> changed) {
		Map<String, Object> row = new LinkedHashMap<>(Map.of("user_id", userId, "ticket_id", ticketId, "type",
				"TEAM_REPLIED", "message", "Ravi replied to your ticket HD-1.", "created_at", AT));
		row.putAll(changed);
		return jdbc.queryForObject("insert into notifications (" + String.join(", ", row.keySet()) + ") values (?"
				+ ", ?".repeat(row.size() - 1) + ") returning id", Long.class, row.values().toArray());
	}

}
