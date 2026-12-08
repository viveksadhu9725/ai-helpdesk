package io.github.viveksadhu9725.helpdesk.ticket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.viveksadhu9725.helpdesk.RepositoryTest;
import io.github.viveksadhu9725.helpdesk.sla.Priority;

/**
 * Migrations V8 and V15: ticket numbers and the rules the database enforces on its own, whatever the
 * application does. Every test starts from a valid row and changes one column.
 */
@RepositoryTest
class TicketSchemaTest {

	private static final Instant CREATED_AT = Instant.parse("2026-12-08T09:30:00Z");

	@Autowired
	private JdbcTemplate jdbc;

	private long customerId;

	@BeforeEach
	void aCustomer() {
		customerId = jdbc.queryForObject("""
				insert into users (email, password_hash, full_name, role, created_at, updated_at)
				values (?, 'hash', 'Asha', 'CUSTOMER', now(), now()) returning id""", Long.class,
				"schema-" + UUID.randomUUID() + "@example.com");
	}

	// --- number ---

	@Test
	void everyTicketGetsItsNumberFromItsId() {
		long first = insert(Map.of());
		long second = insert(Map.of());

		assertThat(first).isGreaterThanOrEqualTo(1001);
		assertThat(numberOf(first)).isEqualTo("HD-" + first);
		assertThat(numberOf(second)).isEqualTo("HD-" + second).isNotEqualTo(numberOf(first));
	}

	@Test
	void aNumberCannotBeChosenByHand() {
		assertThatExceptionOfType(DataAccessException.class).isThrownBy(() -> insert(Map.of("number", "HD-1")))
			.havingRootCause()
			.withMessageContaining("cannot insert a non-DEFAULT value into column \"number\"");
	}

	@Test
	void aNumberCannotBeChangedLater() {
		long id = insert(Map.of());

		assertThatExceptionOfType(DataAccessException.class)
			.isThrownBy(() -> jdbc.update("update tickets set number = 'HD-1' where id = ?", id))
			.havingRootCause()
			.withMessageContaining("column \"number\" can only be updated to DEFAULT");
	}

	@Test
	void numbersHaveAUniqueConstraint() {
		assertThat(jdbc.queryForObject("select pg_get_constraintdef(oid) from pg_constraint where conname = "
				+ "'tickets_number_key'", String.class)).isEqualTo("UNIQUE (number)");
	}

	// --- defaults ---

	@Test
	void aNewTicketStartsOpenMediumUnbreachedAndWithoutSuggestion() {
		Map<String, Object> row = jdbc.queryForMap("select * from tickets where id = ?", insert(Map.of()));

		assertThat(row).containsEntry("status", "OPEN")
			.containsEntry("priority", "MEDIUM")
			.containsEntry("first_response_breached", false)
			.containsEntry("resolution_breached", false)
			.containsEntry("ai_suggestion_status", "NONE")
			.containsEntry("version", 0L);
		assertThat(row).extractingByKeys("category_id", "assignee_id", "first_responded_at", "resolved_at",
				"closed_at", "escalated_at", "escalation_reason", "ai_suggested_category_id", "ai_suggested_priority",
				"ai_confidence", "ai_classified_at", "duplicate_of_id")
			.containsOnlyNulls();
	}

	// --- allowed values ---

	@ParameterizedTest
	@EnumSource(TicketStatus.class)
	void everyStatusInTheCodeIsAccepted(TicketStatus status) {
		assertThat(insert(Map.of("status", status.name()))).isPositive();
	}

	@ParameterizedTest
	@EnumSource(Priority.class)
	void everyPriorityInTheCodeIsAccepted(Priority priority) {
		assertThat(insert(Map.of("priority", priority.name(), "ai_suggested_priority", priority.name()))).isPositive();
	}

	@ParameterizedTest
	@ValueSource(strings = { "NONE", "PENDING", "SUGGESTED", "ACCEPTED", "REJECTED", "FAILED" })
	void everySuggestionStatusIsAccepted(String status) {
		assertThat(insert(Map.of("ai_suggestion_status", status))).isPositive();
	}

	@Test
	void unknownStatusesAreRefused() {
		assertRefused(Map.of("status", "DONE"), "tickets_status_check");
	}

	@Test
	void unknownPrioritiesAreRefused() {
		assertRefused(Map.of("priority", "CRITICAL"), "tickets_priority_check");
	}

	@Test
	void unknownSuggestedPrioritiesAreRefused() {
		assertRefused(Map.of("ai_suggested_priority", "CRITICAL"), "tickets_ai_suggested_priority_check");
	}

	@Test
	void unknownSuggestionStatusesAreRefused() {
		assertRefused(Map.of("ai_suggestion_status", "MAYBE"), "tickets_ai_suggestion_status_check");
	}

	@ParameterizedTest
	@ValueSource(doubles = { -0.01, 1.01 })
	void confidenceOutsideZeroToOneIsRefused(double confidence) {
		assertRefused(Map.of("ai_confidence", confidence), "tickets_ai_confidence_check");
	}

	@ParameterizedTest
	@ValueSource(doubles = { 0, 0.5, 1 })
	void confidenceFromZeroToOneIsAccepted(double confidence) {
		assertThat(insert(Map.of("ai_confidence", confidence))).isPositive();
	}

	// --- text ---

	@ParameterizedTest
	@ValueSource(ints = { 5, 150 })
	void titlesOfFiveToOneHundredFiftyCharactersAreAccepted(int length) {
		assertThat(insert(Map.of("title", "t".repeat(length)))).isPositive();
	}

	@Test
	void titlesShorterThanFiveCharactersAreRefused() {
		assertRefused(Map.of("title", "tttt"), "tickets_title_check");
	}

	@Test
	void titlesLongerThanOneHundredFiftyCharactersAreRefused() {
		assertRefused(Map.of("title", "t".repeat(151)), "character varying(150)");
	}

	@Test
	void titlesPaddedWithSpacesAreRefused() {
		assertRefused(Map.of("title", "Wi-Fi down "), "tickets_title_check");
	}

	@ParameterizedTest
	@ValueSource(ints = { 10, 5000 })
	void descriptionsOfTenToFiveThousandCharactersAreAccepted(int length) {
		assertThat(insert(Map.of("description", "d".repeat(length)))).isPositive();
	}

	@Test
	void descriptionsShorterThanTenCharactersAreRefused() {
		assertRefused(Map.of("description", "ddddddddd"), "tickets_description_check");
	}

	@Test
	void descriptionsLongerThanFiveThousandCharactersAreRefused() {
		assertRefused(Map.of("description", "d".repeat(5001)), "character varying(5000)");
	}

	// --- references ---

	@Test
	void aTicketCannotBeADuplicateOfItself() {
		long id = insert(Map.of());

		assertThatExceptionOfType(DataIntegrityViolationException.class)
			.isThrownBy(() -> jdbc.update("update tickets set duplicate_of_id = id where id = ?", id))
			.withMessageContaining("tickets_not_own_duplicate_check");
	}

	@Test
	void aTicketCanBeADuplicateOfAnother() {
		long original = insert(Map.of());

		assertThat(insert(Map.of("duplicate_of_id", original))).isPositive();
	}

	@Test
	void aTicketNeedsAnExistingCustomer() {
		assertRefused(Map.of("customer_id", 999_999_999L), "tickets_customer_id_fkey");
	}

	@Test
	void aCategoryUsedByATicketCannotBeDeleted() {
		long categoryId = newCategory();
		insert(Map.of("category_id", categoryId));

		assertCategoryDeleteRefused(categoryId, "tickets_category_id_fkey");
	}

	@Test
	void aCategorySuggestedForATicketCannotBeDeleted() {
		long categoryId = newCategory();
		insert(Map.of("ai_suggested_category_id", categoryId));

		assertCategoryDeleteRefused(categoryId, "tickets_ai_suggested_category_id_fkey");
	}

	// --- times ---

	@ParameterizedTest
	@ValueSource(strings = { "first_responded_at", "resolved_at", "closed_at" })
	void nothingHappensToATicketBeforeItExists(String column) {
		Timestamp beforeCreation = Timestamp.from(CREATED_AT.minusMillis(1));

		assertRefused(Map.of("created_at", Timestamp.from(CREATED_AT), column, beforeCreation),
				"tickets_" + column + "_check");
	}

	/** An admin can close a ticket in the moment it arrives, as far as the clock can tell. */
	@ParameterizedTest
	@ValueSource(strings = { "first_responded_at", "resolved_at", "closed_at" })
	void somethingCanHappenInTheMomentATicketIsCreated(String column) {
		Timestamp createdAt = Timestamp.from(CREATED_AT);

		assertThat(insert(Map.of("created_at", createdAt, column, createdAt))).isPositive();
	}

	private void assertCategoryDeleteRefused(long categoryId, String constraint) {
		assertThatExceptionOfType(DataIntegrityViolationException.class)
			.isThrownBy(() -> jdbc.update("delete from categories where id = ?", categoryId))
			.withMessageContaining(constraint);
	}

	private void assertRefused(Map<String, Object> changed, String reason) {
		assertThatExceptionOfType(DataIntegrityViolationException.class).isThrownBy(() -> insert(changed))
			.withMessageContaining(reason);
	}

	private long newCategory() {
		return jdbc.queryForObject("insert into categories (name, created_at, updated_at) values (?, now(), now()) "
				+ "returning id", Long.class, "Schema " + UUID.randomUUID());
	}

	private String numberOf(long id) {
		return jdbc.queryForObject("select number from tickets where id = ?", String.class, id);
	}

	/** Inserts a valid ticket with the given columns replaced or added, and returns its id. */
	private long insert(Map<String, Object> changed) {
		Map<String, Object> columns = new LinkedHashMap<>();
		columns.put("title", "Wi-Fi is down");
		columns.put("description", "No network in the hostel since morning.");
		columns.put("customer_id", customerId);
		columns.put("created_at", Timestamp.from(CREATED_AT));
		columns.putAll(changed);
		List<Object> values = new ArrayList<>(columns.values());
		String placeholders = "?, ".repeat(values.size());
		return jdbc.queryForObject("insert into tickets (" + String.join(", ", columns.keySet())
				+ ", first_response_due_at, resolution_due_at, updated_at) values (" + placeholders
				+ "now(), now(), now()) returning id", Long.class, values.toArray());
	}

}
