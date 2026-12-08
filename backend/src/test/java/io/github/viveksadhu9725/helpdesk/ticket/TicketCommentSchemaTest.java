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
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.viveksadhu9725.helpdesk.RepositoryTest;

/**
 * Migration V10: what the database enforces on comments, whatever the application does. Every test
 * starts from a valid row and changes one column.
 */
@RepositoryTest
class TicketCommentSchemaTest {

	@Autowired
	private JdbcTemplate jdbc;

	private long agentId;

	private long ticketId;

	@BeforeEach
	void aTicketAndAnAgent() {
		agentId = newUser("AGENT");
		ticketId = new TicketRows(jdbc).insert(newUser("CUSTOMER"), Map.of());
	}

	@Test
	void aCommentIsPublicAndWrittenByAPersonUnlessSaidOtherwise() {
		Map<String, Object> row = jdbc.queryForMap("select * from ticket_comments where id = ?", insert(Map.of()));

		assertThat(row).containsEntry("internal", false).containsEntry("source", "HUMAN");
	}

	// --- body ---

	@ParameterizedTest
	@ValueSource(ints = { 1, 5000 })
	void bodiesOfOneToFiveThousandCharactersAreAccepted(int length) {
		assertThat(insert(Map.of("body", "b".repeat(length)))).isPositive();
	}

	@Test
	void bodiesLongerThanFiveThousandCharactersAreRefused() {
		assertRefused(Map.of("body", "b".repeat(5001)), "character varying(5000)");
	}

	@ParameterizedTest
	@ValueSource(strings = { "", " ", "\n", " \t\r\n ", " padded", "padded\n" })
	void blankAndPaddedBodiesAreRefused(String body) {
		assertRefused(Map.of("body", body), "ticket_comments_body_check");
	}

	@Test
	void nullCharactersAreRefused() {
		assertThatExceptionOfType(DataAccessException.class).isThrownBy(() -> insert(Map.of("body", "a\u0000b")))
			.havingRootCause()
			.withMessageContaining("0x00");
	}

	// --- allowed values ---

	@ParameterizedTest
	@ValueSource(strings = { "HUMAN", "AI_ASSISTED" })
	void bothSourcesAreAccepted(String source) {
		assertThat(insert(Map.of("source", source))).isPositive();
	}

	@Test
	void onlyCommentsOfTheSystemHaveNoAuthor() {
		assertThat(insert(row("SYSTEM", null, null))).isPositive();
		assertRefused(row("SYSTEM", agentId, "AGENT"), "ticket_comments_author_check");
	}

	@ParameterizedTest
	@ValueSource(strings = { "HUMAN", "AI_ASSISTED" })
	void aPersonHasBothAnIdAndARole(String source) {
		assertRefused(row(source, null, null), "ticket_comments_author_check");
	}

	@Test
	void anAuthorWithoutARoleIsRefused() {
		assertRefused(row("HUMAN", agentId, null), "ticket_comments_author_check");
	}

	@Test
	void unknownSourcesAreRefused() {
		assertRefused(Map.of("source", "ROBOT"), "ticket_comments_source_check");
	}

	@Test
	void unknownAuthorRolesAreRefused() {
		assertRefused(Map.of("author_role", "BOSS"), "ticket_comments_author_role_check");
	}

	@Test
	void aCustomerCannotHaveWrittenAnInternalComment() {
		assertThat(insert(Map.of("author_role", "CUSTOMER", "internal", false))).isPositive();
		assertThat(insert(Map.of("author_role", "AGENT", "internal", true))).isPositive();
		assertThat(insert(Map.of("author_role", "ADMIN", "internal", true))).isPositive();
		assertRefused(Map.of("author_role", "CUSTOMER", "internal", true), "ticket_comments_internal_check");
	}

	// --- references ---

	@Test
	void aCommentNeedsAnExistingTicket() {
		assertRefused(Map.of("ticket_id", 999_999_999L), "ticket_comments_ticket_id_fkey");
	}

	@Test
	void deletingATicketDeletesItsComments() {
		long id = insert(Map.of());

		jdbc.update("delete from tickets where id = ?", ticketId);

		assertThat(jdbc.queryForObject("select count(*) from ticket_comments where id = ?", Long.class, id)).isZero();
	}

	@Test
	void anAuthorCannotBeDeleted() {
		insert(Map.of());

		assertThatExceptionOfType(DataIntegrityViolationException.class)
			.isThrownBy(() -> jdbc.update("delete from users where id = ?", agentId))
			.withMessageContaining("ticket_comments_author_id_fkey");
	}

	@Test
	void theConversationOfATicketHasAnIndexInReadingOrder() {
		assertThat(jdbc.queryForObject("select indexdef from pg_indexes where indexname = "
				+ "'ticket_comments_ticket_id_created_at_idx'", String.class))
			.endsWith("(ticket_id, created_at, id)");
	}

	private static Map<String, Object> row(String source, Long authorId, String authorRole) {
		Map<String, Object> row = new HashMap<>();
		row.put("source", source);
		row.put("author_id", authorId);
		row.put("author_role", authorRole);
		return row;
	}

	private void assertRefused(Map<String, Object> changed, String reason) {
		assertThatExceptionOfType(DataIntegrityViolationException.class).isThrownBy(() -> insert(changed))
			.withMessageContaining(reason);
	}

	private long newUser(String role) {
		return jdbc.queryForObject("""
				insert into users (email, password_hash, full_name, role, created_at, updated_at)
				values (?, 'hash', 'Ravi', ?, now(), now()) returning id""", Long.class,
				"comment-" + UUID.randomUUID() + "@example.com", role);
	}

	/** Inserts a valid comment with the given columns replaced or added, and returns its id. */
	private long insert(Map<String, Object> changed) {
		Map<String, Object> row = new LinkedHashMap<>(
				Map.of("ticket_id", ticketId, "author_id", agentId, "author_role", "AGENT", "body", "We are on it."));
		row.putAll(changed);
		return jdbc.queryForObject("insert into ticket_comments (" + String.join(", ", row.keySet())
				+ ", created_at) values (" + "?, ".repeat(row.size()) + "now()) returning id", Long.class,
				row.values().toArray());
	}

}
