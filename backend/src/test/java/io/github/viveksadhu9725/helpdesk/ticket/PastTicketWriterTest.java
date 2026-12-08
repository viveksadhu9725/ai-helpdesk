package io.github.viveksadhu9725.helpdesk.ticket;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import io.github.viveksadhu9725.helpdesk.RepositoryTest;
import io.github.viveksadhu9725.helpdesk.category.Category;
import io.github.viveksadhu9725.helpdesk.sla.Priority;
import io.github.viveksadhu9725.helpdesk.sla.SlaDueTimes;
import io.github.viveksadhu9725.helpdesk.user.Role;
import io.github.viveksadhu9725.helpdesk.user.User;

@RepositoryTest
class PastTicketWriterTest {

	private static final Instant CREATED = Instant.parse("2026-01-05T09:00:00Z");

	@Autowired
	private TestEntityManager entities;

	@Autowired
	private NamedParameterJdbcTemplate jdbc;

	/** Late, escalated, assigned, commented on and closed, so that no column is left empty. */
	@Test
	void everyValueIsSaved() {
		User customer = entities.persist(new User("asha@example.com", "hash", "Asha Patel", Role.CUSTOMER));
		User agent = entities.persist(new User("ravi@example.com", "hash", "Ravi Shah", Role.AGENT));
		Category category = entities.persist(new Category("Sports", ""));
		PastTicket past = new PastTicket(new PastTicket.Rules(PastTicketWriterTest::dueTimes, 3, 7), "Wi-Fi is down",
				"No network since morning.", Priority.LOW, category, customer, agent, CREATED);
		past.escalate("The exam is tomorrow.", after(10));
		past.comment(agent, "Router again.", true, after(20));
		past.move(agent, TicketStatus.IN_PROGRESS, "Looking into it.", after(100));
		past.move(agent, TicketStatus.RESOLVED, null, after(700));
		past.runJobsUntil(after(6000));

		new PastTicketWriter(jdbc).insert(List.of(past));

		Ticket saved = all(Ticket.class, "createdAt").getFirst();
		assertThat(values(past.ticket())).doesNotContainNull().doesNotHaveDuplicates();
		assertThat(values(saved)).isEqualTo(values(past.ticket()));
		assertThat(List.of(saved.isFirstResponseBreached(), saved.isResolutionBreached())).containsExactly(true, true);
		assertThat(all(TicketComment.class, "id")).extracting(PastTicketWriterTest::values)
			.containsExactlyElementsOf(past.comments().stream().map(PastTicketWriterTest::values).toList())
			.hasSize(3);
		assertThat(all(TicketEvent.class, "id"))
			.extracting(event -> Arrays.asList(event.getType(), event.getActor() == null ? null : event.getActor().getId(),
					event.getActorRole(), event.getOldValue(), event.getNewValue(), event.getCreatedAt()))
			.containsExactlyElementsOf(past.changes()
				.stream()
				.map(change -> Arrays.asList(change.type(), change.actorId(), change.actorRole(), change.oldValue(),
						change.newValue(), change.at()))
				.toList());
	}

	/** Without the two flags, which are both true here. */
	private static List<Object> values(Ticket ticket) {
		return Arrays.asList(ticket.getTitle(), ticket.getDescription(), ticket.getStatus(), ticket.getPriority(),
				"category " + ticket.getCategory().getId(), "customer " + ticket.getCustomer().getId(),
				"assignee " + ticket.getAssignee().getId(), ticket.getFirstResponseDueAt(), ticket.getResolutionDueAt(),
				ticket.getFirstRespondedAt(), ticket.getResolvedAt(), ticket.getClosedAt(), ticket.getEscalatedAt(),
				ticket.getEscalationReason(), ticket.getCreatedAt());
	}

	private static List<Object> values(TicketComment comment) {
		return Arrays.asList(comment.getAuthor() == null ? null : comment.getAuthor().getId(), comment.getAuthorRole(),
				comment.getBody(), comment.isInternal(), comment.getSource(), comment.getCreatedAt());
	}

	private <T> List<T> all(Class<T> type, String order) {
		return entities.getEntityManager()
			.createQuery("select e from " + type.getSimpleName() + " e order by e." + order, type)
			.getResultList();
	}

	private static SlaDueTimes dueTimes(Priority priority, Instant from) {
		return new SlaDueTimes(from.plus(Duration.ofMinutes(90)), from.plus(Duration.ofMinutes(600)));
	}

	private static Instant after(long minutes) {
		return CREATED.plus(Duration.ofMinutes(minutes));
	}

}
