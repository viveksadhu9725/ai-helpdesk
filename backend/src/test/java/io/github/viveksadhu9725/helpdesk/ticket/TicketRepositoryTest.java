package io.github.viveksadhu9725.helpdesk.ticket;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.domain.Sort.Direction;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import io.github.viveksadhu9725.helpdesk.MutableClock;
import io.github.viveksadhu9725.helpdesk.RepositoryTest;
import io.github.viveksadhu9725.helpdesk.sla.Priority;
import io.github.viveksadhu9725.helpdesk.sla.SlaDueTimes;
import io.github.viveksadhu9725.helpdesk.user.Role;
import io.github.viveksadhu9725.helpdesk.user.User;
import io.github.viveksadhu9725.helpdesk.user.UserRepository;
import jakarta.persistence.EntityManager;

/** What the mapping and the sort fields do against a real PostgreSQL. */
@RepositoryTest
class TicketRepositoryTest {

	private static final Instant CREATED = RepositoryTest.START;

	@Autowired
	private TicketRepository tickets;

	@Autowired
	private UserRepository users;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private EntityManager entityManager;

	@Autowired
	private MutableClock clock;

	private User customer;

	@BeforeEach
	void aCustomer() {
		clock.setInstant(CREATED);
		customer = users.save(new User("repo-" + UUID.randomUUID() + "@example.com", "hash", "Asha", Role.CUSTOMER));
	}

	@Test
	void aSavedTicketKnowsItsNumber() {
		Ticket saved = save(Priority.LOW);

		assertThat(saved.getNumber()).isEqualTo("HD-" + saved.getId());
	}

	@Test
	void aNewTicketWasLastUpdatedWhenItWasCreated() {
		// Real clocks move between the moment the service creates the ticket and the insert.
		clock.advance(Duration.ofMillis(5));

		Ticket saved = save(Priority.LOW);

		assertThat(saved.getCreatedAt()).isEqualTo(CREATED);
		assertThat(saved.getUpdatedAt()).isEqualTo(CREATED);
	}

	/** PostgreSQL refuses an update that mentions the generated number, so Hibernate must leave it out. */
	@Test
	void aChangedTicketKeepsItsNumberAndGetsANewVersionAndUpdateTime() {
		Ticket ticket = save(Priority.LOW);
		String number = ticket.getNumber();
		clock.advance(Duration.ofHours(1));

		// Tickets can't be edited yet, so there is no method for this.
		ReflectionTestUtils.setField(ticket, "title", "Wi-Fi is slow");
		tickets.saveAndFlush(ticket);
		entityManager.clear();

		Ticket changed = tickets.findById(ticket.getId()).orElseThrow();
		assertThat(changed.getTitle()).isEqualTo("Wi-Fi is slow");
		assertThat(changed.getNumber()).isEqualTo(number);
		assertThat(changed.getVersion()).isEqualTo(1);
		assertThat(changed.getCreatedAt()).isEqualTo(CREATED);
		assertThat(changed.getUpdatedAt()).isEqualTo(CREATED.plus(Duration.ofHours(1)));
	}

	@Test
	void prioritySortsFromLeastToMostUrgent() {
		for (Priority priority : List.of(Priority.HIGH, Priority.LOW, Priority.URGENT, Priority.MEDIUM)) {
			save(priority);
		}

		assertThat(sortedBy("priority", Direction.ASC)).extracting(Ticket::getPriority)
			.containsExactly(Priority.values());
		assertThat(sortedBy("priority", Direction.DESC)).extracting(Ticket::getPriority)
			.containsExactly(Priority.URGENT, Priority.HIGH, Priority.MEDIUM, Priority.LOW);
	}

	@Test
	void statusSortsInWorkflowOrder() {
		for (TicketStatus status : Arrays.asList(TicketStatus.values()).reversed()) {
			jdbc.update("update tickets set status = ? where id = ?", status.name(), save(Priority.LOW).getId());
		}
		entityManager.clear();

		assertThat(sortedBy("status", Direction.ASC)).extracting(Ticket::getStatus)
			.containsExactly(TicketStatus.values());
	}

	@Test
	void numberSortsAsANumberNotAsText() {
		// As text, HD-10000 would come before HD-9999.
		insertWithId(10_000_000);
		insertWithId(9_999_999);

		assertThat(sortedBy("number", Direction.ASC)).extracting(Ticket::getNumber)
			.containsExactly("HD-9999999", "HD-10000000");
	}

	private void insertWithId(long id) {
		jdbc.update("""
				insert into tickets (id, title, description, customer_id, first_response_due_at, resolution_due_at,
				created_at, updated_at) overriding system value
				values (?, 'Wi-Fi is down', 'No network since morning.', ?, now(), now(), now(), now())""", id,
				customer.getId());
	}

	private List<Ticket> sortedBy(String field, Direction direction) {
		return tickets
			.findAll(Specification.where(TicketSpecifications.hasCustomer(customer.getId())),
					TicketSorting.toEntitySort(PageRequest.of(0, 20, Sort.by(direction, field, "id"))))
			.getContent();
	}

	private Ticket save(Priority priority) {
		return tickets.saveAndFlush(new Ticket("Wi-Fi is down", "No network since morning.", priority, null, customer,
				customer, CREATED, new SlaDueTimes(CREATED, CREATED)));
	}

}
