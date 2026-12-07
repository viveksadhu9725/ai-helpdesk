package io.github.viveksadhu9725.helpdesk.ticket;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.jpa.domain.PredicateSpecification;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.viveksadhu9725.helpdesk.RepositoryTest;
import io.github.viveksadhu9725.helpdesk.sla.Priority;

/** Each filter on its own, against a real PostgreSQL. Every test starts with an empty ticket table. */
@RepositoryTest
class TicketSpecificationsTest {

	@Autowired
	private TicketRepository tickets;

	@Autowired
	private JdbcTemplate jdbc;

	private long customer;

	@BeforeEach
	void aCustomer() {
		customer = user("CUSTOMER");
	}

	@Test
	void hasStatusInMatchesAnyOfTheStatuses() {
		long open = ticket(Map.of("status", "OPEN"));
		long closed = ticket(Map.of("status", "CLOSED"));
		ticket(Map.of("status", "RESOLVED"));

		assertThat(matching(TicketSpecifications.hasStatusIn(Set.of(TicketStatus.OPEN, TicketStatus.CLOSED))))
			.containsExactlyInAnyOrder(open, closed);
	}

	@Test
	void hasPriorityInMatchesAnyOfThePriorities() {
		long low = ticket(Map.of("priority", "LOW"));
		long high = ticket(Map.of("priority", "HIGH"));
		ticket(Map.of("priority", "URGENT"));

		assertThat(matching(TicketSpecifications.hasPriorityIn(Set.of(Priority.LOW, Priority.HIGH))))
			.containsExactlyInAnyOrder(low, high);
	}

	@Test
	void hasCategoryLeavesOutOtherAndMissingCategories() {
		List<Long> categories = jdbc.queryForList("select id from categories order by id limit 2", Long.class);
		long found = ticket(Map.of("category_id", categories.get(0)));
		ticket(Map.of("category_id", categories.get(1)));
		ticket(Map.of());

		assertThat(matching(TicketSpecifications.hasCategory(categories.get(0)))).containsExactly(found);
	}

	@Test
	void hasCustomerLeavesOutOtherCustomers() {
		long found = ticket(Map.of());
		new TicketRows(jdbc).insert(user("CUSTOMER"), Map.of());

		assertThat(matching(TicketSpecifications.hasCustomer(customer))).containsExactly(found);
	}

	@Test
	void hasAssigneeLeavesOutOtherAgentsAndUnassignedTickets() {
		long agent = user("AGENT");
		long found = ticket(Map.of("assignee_id", agent));
		ticket(Map.of("assignee_id", user("AGENT")));
		ticket(Map.of());

		assertThat(matching(TicketSpecifications.hasAssignee(agent))).containsExactly(found);
	}

	@Test
	void isUnassignedWorksBothWays() {
		long unassigned = ticket(Map.of());
		long assigned = ticket(Map.of("assignee_id", user("AGENT")));

		assertThat(matching(TicketSpecifications.isUnassigned(true))).containsExactly(unassigned);
		assertThat(matching(TicketSpecifications.isUnassigned(false))).containsExactly(assigned);
	}

	@Test
	void isBreachedLooksAtBothDeadlines() {
		long onTime = ticket(Map.of());
		long lateAnswer = ticket(Map.of("first_response_breached", true));
		long lateSolution = ticket(Map.of("resolution_breached", true));

		assertThat(matching(TicketSpecifications.isBreached(true))).containsExactlyInAnyOrder(lateAnswer, lateSolution);
		assertThat(matching(TicketSpecifications.isBreached(false))).containsExactly(onTime);
	}

	@Test
	void createdFromIncludesTheMomentAndCreatedBeforeDoesNot() {
		Instant noon = Instant.parse("2026-12-01T12:00:00Z");
		long before = ticket(Map.of("created_at", OffsetDateTime.parse("2026-12-01T11:59:59.999999Z")));
		long atNoon = ticket(Map.of("created_at", OffsetDateTime.parse("2026-12-01T12:00:00Z")));

		assertThat(matching(TicketSpecifications.createdFrom(noon))).containsExactly(atNoon);
		assertThat(matching(TicketSpecifications.createdBefore(noon))).containsExactly(before);
	}

	@Test
	void containsWordSearchesTitleAndDescriptionIgnoringCase() {
		long inTitle = ticket(Map.of("title", "PRINTER is jammed"));
		long inDescription = ticket(Map.of("description", "The printers are jammed."));
		ticket(Map.of());

		assertThat(matching(TicketSpecifications.containsWord("Printer"))).containsExactlyInAnyOrder(inTitle,
				inDescription);
	}

	@Test
	void containsWordTreatsWildcardsLiterally() {
		long found = ticket(Map.of("title", "Battery at 5% a_b \\"));
		ticket(Map.of("title", "Battery at 50 axb"));

		for (String word : List.of("5%", "a_b", "\\")) {
			assertThat(matching(TicketSpecifications.containsWord(word))).as(word).containsExactly(found);
		}
	}

	@Test
	void containsWordMatchesTheStartOfTheNumberOnly() {
		long found = ticket(Map.of("id", 77_123_456L));
		ticket(Map.of("id", 88_771_234L));

		assertThat(matching(TicketSpecifications.containsWord("771"))).containsExactly(found);
		assertThat(matching(TicketSpecifications.containsWord("hd-771"))).containsExactly(found);
	}

	private List<Long> matching(PredicateSpecification<Ticket> filter) {
		return tickets.findAll(filter).stream().map(Ticket::getId).toList();
	}

	private long ticket(Map<String, ?> columns) {
		return new TicketRows(jdbc).insert(customer, columns);
	}

	private long user(String role) {
		return jdbc.queryForObject("""
				insert into users (email, password_hash, full_name, role, created_at, updated_at)
				values (?, 'hash', 'Asha', ?, now(), now()) returning id""", Long.class,
				"spec-" + UUID.randomUUID() + "@example.com", role);
	}

}
