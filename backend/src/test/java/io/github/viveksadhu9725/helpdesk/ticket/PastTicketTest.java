package io.github.viveksadhu9725.helpdesk.ticket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.tuple;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import io.github.viveksadhu9725.helpdesk.common.error.ForbiddenException;
import io.github.viveksadhu9725.helpdesk.common.error.InvalidStatusTransitionException;
import io.github.viveksadhu9725.helpdesk.sla.Priority;
import io.github.viveksadhu9725.helpdesk.sla.SlaDueTimes;
import io.github.viveksadhu9725.helpdesk.user.Role;
import io.github.viveksadhu9725.helpdesk.user.User;

/** With the default SLA policies and three days until a resolved ticket closes by itself. */
class PastTicketTest {

	private static final Instant CREATED = Instant.parse("2026-12-01T10:00:20Z");

	private static final PastTicket.Rules RULES = new PastTicket.Rules(PastTicketTest::dueTimes, 3, 7);

	private final User customer = user(10L, "Asha Patel", Role.CUSTOMER);

	private final User agent = user(20L, "Ravi Shah", Role.AGENT);

	private final User colleague = user(21L, "Meera Joshi", Role.AGENT);

	private final User admin = user(30L, "Boss", Role.ADMIN);

	private final PastTicket past = new PastTicket(RULES, "Wi-Fi is down", "No network since morning.", Priority.MEDIUM,
			null, customer, customer, CREATED);

	@Test
	void aWholeLifeLeavesTheSameTracesAsARealOne() {
		past.move(agent, TicketStatus.IN_PROGRESS, "Looking into it.", after("20m"));
		past.move(agent, TicketStatus.WAITING_ON_CUSTOMER, "Which room?", after("30m"));
		past.comment(customer, "Room 12.", false, after("50m"));
		past.comment(agent, "Router again.", true, after("60m"));
		past.move(agent, TicketStatus.RESOLVED, "Restarted.", after("70m"));
		past.move(customer, TicketStatus.CLOSED, null, after("80m"));

		Ticket ticket = past.ticket();
		assertThat(ticket.getStatus()).isEqualTo(TicketStatus.CLOSED);
		assertThat(ticket.getAssignee()).isEqualTo(agent);
		assertThat(ticket.getFirstRespondedAt()).isEqualTo(after("20m"));
		assertThat(ticket.getResolvedAt()).isEqualTo(after("70m"));
		assertThat(ticket.getClosedAt()).isEqualTo(ticket.getUpdatedAt()).isEqualTo(after("80m"));
		assertThat(past.comments()).extracting(TicketComment::getBody)
			.containsExactly("Looking into it.", "Which room?", "Room 12.", "Router again.", "Restarted.");
		assertThat(past.changes()).extracting(TicketChange::type, TicketChange::actorId, TicketChange::newValue)
			.containsExactly(tuple(TicketEventType.CREATED, 10L, "OPEN"),
					tuple(TicketEventType.STATUS_CHANGED, 20L, "IN_PROGRESS"),
					tuple(TicketEventType.ASSIGNED, 20L, "Ravi Shah (#20)"),
					tuple(TicketEventType.COMMENTED, 20L, "PUBLIC"),
					tuple(TicketEventType.STATUS_CHANGED, 20L, "WAITING_ON_CUSTOMER"),
					tuple(TicketEventType.COMMENTED, 20L, "PUBLIC"),
					tuple(TicketEventType.COMMENTED, 10L, "PUBLIC"),
					tuple(TicketEventType.STATUS_CHANGED, 10L, "IN_PROGRESS"),
					tuple(TicketEventType.COMMENTED, 20L, "INTERNAL"),
					tuple(TicketEventType.STATUS_CHANGED, 20L, "RESOLVED"),
					tuple(TicketEventType.COMMENTED, 20L, "PUBLIC"),
					tuple(TicketEventType.STATUS_CHANGED, 10L, "CLOSED"));
	}

	@Test
	void anInternalNoteIsNoAnswer() {
		past.comment(agent, "Who knows this router?", true, after("20m"));

		assertThat(past.ticket().getFirstRespondedAt()).isNull();
	}

	@Test
	void stepsThatTheWorkflowForbidsAreRefused() {
		assertThatExceptionOfType(InvalidStatusTransitionException.class)
			.isThrownBy(() -> past.move(customer, TicketStatus.RESOLVED, null, after("1m")));
		assertThatExceptionOfType(ForbiddenException.class)
			.isThrownBy(() -> past.assign(agent, colleague, after("2m")));
	}

	@Test
	void onlyAnAdminTakesATicketAwayFromSomebody() {
		past.assign(agent, agent, after("1m"));

		assertThatIllegalStateException().isThrownBy(() -> past.assign(colleague, colleague, after("2m")));
		past.assign(admin, colleague, after("3m"));

		assertThat(past.ticket().getAssignee()).isEqualTo(colleague);
	}

	/** The reply keeps the ticket from being closed, so only the window can stop the customer. */
	@Test
	void theCustomerReopensOnlyWithinTheWindow() {
		past.move(agent, TicketStatus.IN_PROGRESS, null, after("10m"));
		past.move(agent, TicketStatus.RESOLVED, "Restarted.", after("60m"));
		past.comment(customer, "Not sure yet.", false, after("70m"));
		Instant end = after("60m").plus(Duration.ofDays(7));

		assertThatIllegalStateException()
			.isThrownBy(() -> past.move(customer, TicketStatus.IN_PROGRESS, "Down again.", end.plusSeconds(1)));
		past.move(agent, TicketStatus.IN_PROGRESS, "It is down again.", end.plusSeconds(2));

		assertThat(past.ticket().getStatus()).isEqualTo(TicketStatus.IN_PROGRESS);
	}

	@Test
	void timeOnlyMovesForward() {
		past.comment(customer, "Hello?", false, after("20m"));

		assertThatIllegalStateException().isThrownBy(() -> past.comment(customer, "Earlier?", false, after("19m")));
		assertThatIllegalStateException().isThrownBy(() -> past.runJobsUntil(after("19m")));
	}

	@Test
	void aClosedTicketGetsNoMoreComments() {
		past.move(customer, TicketStatus.CLOSED, "Works again.", after("20m"));

		assertThatIllegalStateException().isThrownBy(() -> past.comment(customer, "Or not.", false, after("30m")));
	}

	@Test
	void aMissedDeadlineIsFoundByTheNextRunOfTheJob() {
		past.runJobsUntil(after("479m"));
		assertThat(past.ticket().isFirstResponseBreached()).isFalse();

		// MEDIUM: 8 hours for the first response. Then HIGH: 24 hours for the solution.
		past.runJobsUntil(after("1439m"));
		assertThat(past.ticket().isFirstResponseBreached()).isTrue();
		assertThat(past.ticket().isResolutionBreached()).isFalse();
		assertThat(past.ticket().getPriority()).isEqualTo(Priority.HIGH);
		assertThat(past.changes()).last().satisfies(change -> {
			assertThat(change.actorId()).isNull();
			assertThat(change.at()).isEqualTo("2026-12-01T18:01:00Z").isEqualTo(past.ticket().getUpdatedAt());
		});

		past.runJobsUntil(after("1441m"));
		assertThat(past.ticket().isResolutionBreached()).isTrue();
		assertThat(past.ticket().getPriority()).isEqualTo(Priority.URGENT);
	}

	@Test
	void anAnswerInTimeIsNoBreach() {
		past.comment(agent, "We are on it.", false, after("479m"));
		past.runJobsUntil(after("1500m"));

		assertThat(past.ticket().isFirstResponseBreached()).isFalse();
		assertThat(past.ticket().getPriority()).isEqualTo(Priority.MEDIUM);
	}

	@Test
	void theCustomerEscalatesOnce() {
		past.escalate("The exam is tomorrow.", after("60m"));

		assertThat(past.ticket().getPriority()).isEqualTo(Priority.HIGH);
		assertThat(past.ticket().getEscalatedAt()).isEqualTo(after("60m"));
		assertThat(past.ticket().getResolutionDueAt()).isEqualTo(after("1440m"));
		assertThatIllegalStateException().isThrownBy(() -> past.escalate("It really is.", after("70m")));
	}

	@Test
	void aForgottenSolutionIsClosedByTheHourlyJob() {
		past.move(agent, TicketStatus.IN_PROGRESS, null, after("10m"));
		past.move(agent, TicketStatus.RESOLVED, "Restarted.", after("60m"));

		past.runJobsUntil(Instant.parse("2026-12-04T11:09:59Z"));
		assertThat(past.ticket().getStatus()).isEqualTo(TicketStatus.RESOLVED);

		past.runJobsUntil(Instant.parse("2026-12-30T00:00:00Z"));
		assertThat(past.ticket().getClosedAt()).isEqualTo("2026-12-04T11:10:00Z");
		assertThat(past.comments()).last().satisfies(comment -> {
			assertThat(comment.getSource()).isEqualTo(CommentSource.SYSTEM);
			assertThat(comment.getBody()).contains("closed automatically").contains("3 days");
		});
	}

	@Test
	void aSolutionTheCustomerCommentedOnStaysOpenForThem() {
		past.move(agent, TicketStatus.IN_PROGRESS, null, after("10m"));
		past.move(agent, TicketStatus.RESOLVED, "Restarted.", after("60m"));
		past.comment(customer, "Still slow.", false, after("90m"));

		past.runJobsUntil(Instant.parse("2026-12-30T00:00:00Z"));

		assertThat(past.ticket().getStatus()).isEqualTo(TicketStatus.RESOLVED);
	}

	@Test
	void anAdminAssignsAndAnAgentSorts() {
		past.assign(admin, agent, after("5m"));
		past.changePriority(agent, Priority.LOW, after("6m"));

		assertThat(past.ticket().getStatus()).isEqualTo(TicketStatus.OPEN);
		assertThat(past.ticket().getAssignee()).isEqualTo(agent);
		assertThat(past.ticket().getFirstResponseDueAt()).isEqualTo(after("1440m"));
		assertThatIllegalStateException().isThrownBy(() -> past.changePriority(customer, Priority.URGENT, after("7m")));
	}

	private static Instant after(String duration) {
		return CREATED.plus(Duration.parse("PT" + duration));
	}

	private static SlaDueTimes dueTimes(Priority priority, Instant from) {
		return switch (priority) {
			case LOW -> dueAfter(from, 1440, 7200);
			case MEDIUM -> dueAfter(from, 480, 4320);
			case HIGH -> dueAfter(from, 120, 1440);
			case URGENT -> dueAfter(from, 30, 240);
		};
	}

	private static SlaDueTimes dueAfter(Instant from, long firstResponse, long resolution) {
		return new SlaDueTimes(from.plus(Duration.ofMinutes(firstResponse)), from.plus(Duration.ofMinutes(resolution)));
	}

	private static User user(Long id, String name, Role role) {
		User user = new User("user-" + id + "@example.com", "hash", name, role);
		ReflectionTestUtils.setField(user, "id", id);
		return user;
	}

}
