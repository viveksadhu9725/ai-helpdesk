package io.github.viveksadhu9725.helpdesk.ticket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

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

/**
 * Migration V11: what the database enforces on the history of a ticket. Every test starts from a
 * valid row and changes one column.
 */
@RepositoryTest
class TicketEventSchemaTest {

	@Autowired
	private JdbcTemplate jdbc;

	private long agentId;

	private long ticketId;

	@BeforeEach
	void aTicketAndAnAgent() {
		agentId = newUser("AGENT");
		ticketId = new TicketRows(jdbc).insert(newUser("CUSTOMER"), Map.of());
	}

	/** Also fails when a type is added in Java but not in the database. */
	@ParameterizedTest
	@EnumSource(TicketEventType.class)
	void everyTypeOfTheApplicationIsAccepted(TicketEventType type) {
		assertThat(insert(Map.of("type", type.name()))).isPositive();
	}

	@Test
	void unknownTypesAreRefused() {
		assertRefused(Map.of("type", "RENAMED"), "ticket_events_type_check");
	}

	@Test
	void theSystemHasNoIdAndNoRole() {
		assertThat(insert(row("actor_id", null, "actor_role", null))).isPositive();
	}

	@Test
	void aPersonHasBothAnIdAndARole() {
		assertRefused(row("actor_role", null), "ticket_events_actor_check");
		assertRefused(row("actor_id", null), "ticket_events_actor_check");
	}

	@Test
	void unknownRolesAreRefused() {
		assertRefused(Map.of("actor_role", "BOSS"), "ticket_events_actor_role_check");
	}

	@Test
	void valuesAreShort() {
		assertThat(insert(Map.of("old_value", "x".repeat(200), "new_value", "x".repeat(200)))).isPositive();
		assertRefused(Map.of("new_value", "x".repeat(201)), "character varying(200)");
	}

	@Test
	void anEventNeedsAnExistingTicket() {
		assertRefused(Map.of("ticket_id", 999_999_999L), "ticket_events_ticket_id_fkey");
	}

	@Test
	void deletingATicketDeletesItsHistory() {
		long id = insert(Map.of());

		jdbc.update("delete from tickets where id = ?", ticketId);

		assertThat(jdbc.queryForObject("select count(*) from ticket_events where id = ?", Long.class, id)).isZero();
	}

	/** Otherwise the history would say that the system did it. */
	@Test
	void aPersonInTheHistoryCannotBeDeleted() {
		insert(Map.of());

		assertThatExceptionOfType(DataIntegrityViolationException.class)
			.isThrownBy(() -> jdbc.update("delete from users where id = ?", agentId))
			.withMessageContaining("ticket_events_actor_id_fkey");
	}

	@Test
	void theHistoryOfATicketHasAnIndexInReadingOrder() {
		assertThat(jdbc.queryForObject("select indexdef from pg_indexes where indexname = "
				+ "'ticket_events_ticket_id_created_at_idx'", String.class))
			.endsWith("(ticket_id, created_at, id)");
	}

	private void assertRefused(Map<String, Object> changed, String reason) {
		// In a savepoint of its own: PostgreSQL refuses everything after an error in a transaction.
		jdbc.execute("savepoint before_the_error");
		assertThatExceptionOfType(DataIntegrityViolationException.class).isThrownBy(() -> insert(changed))
			.withMessageContaining(reason);
		jdbc.execute("rollback to savepoint before_the_error");
	}

	/** Like Map.of, but with nulls. */
	private static Map<String, Object> row(Object... keysAndValues) {
		Map<String, Object> row = new HashMap<>();
		for (int i = 0; i < keysAndValues.length; i += 2) {
			row.put((String) keysAndValues[i], keysAndValues[i + 1]);
		}
		return row;
	}

	private long newUser(String role) {
		return jdbc.queryForObject("""
				insert into users (email, password_hash, full_name, role, created_at, updated_at)
				values (?, 'hash', 'Ravi', ?, now(), now()) returning id""", Long.class,
				"event-" + UUID.randomUUID() + "@example.com", role);
	}

	/** Inserts a valid event with the given columns replaced or added, and returns its id. */
	private long insert(Map<String, Object> changed) {
		Map<String, Object> row = new LinkedHashMap<>(
				Map.of("ticket_id", ticketId, "actor_id", agentId, "actor_role", "AGENT", "type", "CREATED"));
		row.putAll(changed);
		return jdbc.queryForObject("insert into ticket_events (" + String.join(", ", row.keySet())
				+ ", created_at) values (" + "?, ".repeat(row.size()) + "now()) returning id", Long.class,
				row.values().toArray());
	}

}
