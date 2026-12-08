package io.github.viveksadhu9725.helpdesk.ticket;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.test.util.ReflectionTestUtils;

import io.github.viveksadhu9725.helpdesk.sla.Priority;
import io.github.viveksadhu9725.helpdesk.sla.SlaDueTimes;
import io.github.viveksadhu9725.helpdesk.user.Role;
import io.github.viveksadhu9725.helpdesk.user.User;

/** When a ticket has missed a deadline, and what follows from it. Answer due after 4 hours, solution after 12. */
class TicketDeadlineTest {

	private static final Instant CREATED = Instant.parse("2026-12-08T00:00:00Z");

	private static final Duration MOMENT = Duration.ofNanos(1000);

	private final User customer = user(10L, Role.CUSTOMER);

	private final User agent = user(20L, Role.AGENT);

	private Ticket ticket;

	@BeforeEach
	void anOpenTicket() {
		ticket = new Ticket("Wi-Fi is down", "No network since morning.", Priority.MEDIUM, null, customer, customer,
				CREATED, due(4, 12));
		ReflectionTestUtils.setField(ticket, "id", 1001L);
		ticket.takeChanges();
	}

	// --- marking ---

	@Test
	void eachDeadlineIsMarkedAtItsExactMomentAndOnlyOnce() {
		assertThat(ticket.markIfMissed(SlaDeadline.FIRST_RESPONSE, at(4).minus(MOMENT))).isFalse();
		assertThat(ticket.markIfMissed(SlaDeadline.FIRST_RESPONSE, at(4))).isTrue();
		assertThat(ticket.markIfMissed(SlaDeadline.FIRST_RESPONSE, at(5))).isFalse();
		assertThat(ticket.markIfMissed(SlaDeadline.RESOLUTION, at(12).minus(MOMENT))).isFalse();
		assertThat(ticket.markIfMissed(SlaDeadline.RESOLUTION, at(12))).isTrue();

		assertMarks(true, true);
		assertThat(ticket.takeChanges()).containsExactly(breach("FIRST_RESPONSE", at(4)), breach("RESOLUTION", at(12)));
	}

	@ParameterizedTest
	@EnumSource(TicketStatus.class)
	void onlyTicketsThatStillNeedWorkCanMissADeadline(TicketStatus status) {
		ReflectionTestUtils.setField(ticket, "status", status);
		boolean active = status != TicketStatus.RESOLVED && status != TicketStatus.CLOSED;

		assertThat(ticket.markIfMissed(SlaDeadline.FIRST_RESPONSE, at(20))).isEqualTo(active);
		assertThat(ticket.markIfMissed(SlaDeadline.RESOLUTION, at(20))).isEqualTo(active);
		assertMarks(active, active);
	}

	// --- too late, but before the job came by ---

	@Test
	void anAnswerInTimeIsNotMarkedLater() {
		ticket.recordResponse(agent, at(4).minus(MOMENT));

		assertThat(ticket.markIfMissed(SlaDeadline.FIRST_RESPONSE, at(5))).isFalse();
		assertMarks(false, false);
	}

	/** Only the first-response mark: the job must still find the missed solution, and raise the priority. */
	@Test
	void aLateAnswerMarksTheMissedFirstResponse() {
		ticket.recordResponse(agent, at(13));

		assertMarks(true, false);
		assertThat(ticket.takeChanges()).containsExactly(breach("FIRST_RESPONSE", at(13)));
	}

	@Test
	void theCustomersOwnCommentIsNoLateAnswer() {
		ticket.recordResponse(customer, at(5));

		assertMarks(false, false);
	}

	@Test
	void resolvingTooLateMarksBothDeadlines() {
		move(TicketStatus.IN_PROGRESS, agent, TicketActor.AGENT, at(12));
		move(TicketStatus.RESOLVED, agent, TicketActor.AGENT, at(12));

		assertMarks(true, true);
	}

	@Test
	void resolvingInTimeMarksNothing() {
		ticket.recordResponse(agent, at(1));
		move(TicketStatus.IN_PROGRESS, agent, TicketActor.AGENT, at(1));
		move(TicketStatus.RESOLVED, agent, TicketActor.AGENT, at(12).minus(MOMENT));

		assertMarks(false, false);
	}

	/** Cancelled after nobody had answered in time. */
	@Test
	void cancellingMarksWhatWasMissedUntilThen() {
		move(TicketStatus.CLOSED, customer, TicketActor.OWNER, at(5));

		assertMarks(true, false);
		assertThat(ticket.takeChanges()).first().isEqualTo(breach("FIRST_RESPONSE", at(5)));
	}

	// --- raising the priority after a breach ---

	@Test
	void aBreachRaisesThePriorityByOneLevel() {
		ticket.markIfMissed(SlaDeadline.FIRST_RESPONSE, at(4));
		ticket.takeChanges();

		assertThat(ticket.escalateAfterBreach(Priority.HIGH, due(2, 6), at(4))).isTrue();

		assertThat(ticket.getPriority()).isEqualTo(Priority.HIGH);
		assertThat(ticket.getFirstResponseDueAt()).isEqualTo(at(2));
		assertThat(ticket.getResolutionDueAt()).isEqualTo(at(6));
		assertMarks(true, false);
		assertThat(ticket.getEscalatedAt()).as("the customer can still escalate").isNull();
		assertThat(ticket.takeChanges()).containsExactly(system(TicketEventType.ESCALATED, null, null, at(4)),
				system(TicketEventType.PRIORITY_CHANGED, "MEDIUM", "HIGH", at(4)));
	}

	/** Otherwise the mark would go away, and the same ticket would be marked and raised again. */
	@Test
	void aBreachNeverGivesMoreTime() {
		ticket.markIfMissed(SlaDeadline.FIRST_RESPONSE, at(4));

		ticket.escalateAfterBreach(Priority.HIGH, due(8, 24), at(4));

		assertThat(ticket.getFirstResponseDueAt()).isEqualTo(at(4));
		assertThat(ticket.getResolutionDueAt()).isEqualTo(at(12));
		assertMarks(true, false);
	}

	@Test
	void anUrgentTicketStaysAsItIs() {
		ticket.changePriority(Priority.URGENT, due(1, 3), agent, at(0));
		ticket.takeChanges();

		assertThat(ticket.escalateAfterBreach(Priority.URGENT, due(0, 1), at(1))).isFalse();

		assertThat(ticket.getFirstResponseDueAt()).isEqualTo(at(1));
		assertThat(ticket.takeChanges()).isEmpty();
	}

	// --- priority of finished tickets ---

	/** Its deadlines are history, and so is whether they were met. */
	@ParameterizedTest
	@EnumSource(names = { "RESOLVED", "CLOSED" })
	void aNewPriorityDoesNotChangeTheDeadlinesOfAFinishedTicket(TicketStatus status) {
		ticket.markIfMissed(SlaDeadline.FIRST_RESPONSE, at(4));
		ReflectionTestUtils.setField(ticket, "status", status);

		ticket.changePriority(Priority.LOW, due(8, 24), agent, at(5));

		assertThat(ticket.getPriority()).isEqualTo(Priority.LOW);
		assertThat(ticket.getFirstResponseDueAt()).isEqualTo(at(4));
		assertThat(ticket.getResolutionDueAt()).isEqualTo(at(12));
		assertMarks(true, false);
	}

	private void move(TicketStatus to, User actor, TicketActor role, Instant now) {
		ticket.apply(TicketStateMachine.require(ticket.getStatus(), to, role), actor, now);
	}

	private void assertMarks(boolean firstResponse, boolean resolution) {
		assertThat(List.of(ticket.isFirstResponseBreached(), ticket.isResolutionBreached()))
			.isEqualTo(List.of(firstResponse, resolution));
	}

	private static TicketChange breach(String deadline, Instant at) {
		return system(TicketEventType.SLA_BREACHED, null, deadline, at);
	}

	private static TicketChange system(TicketEventType type, String oldValue, String newValue, Instant at) {
		return new TicketChange(1001L, type, null, null, oldValue, newValue, at, null);
	}

	private static SlaDueTimes due(int firstResponse, int resolution) {
		return new SlaDueTimes(at(firstResponse), at(resolution));
	}

	private static Instant at(int hour) {
		return CREATED.plus(Duration.ofHours(hour));
	}

	private static User user(Long id, Role role) {
		User user = new User("user-" + id + "@example.com", "hash", "User " + id, role);
		ReflectionTestUtils.setField(user, "id", id);
		return user;
	}

}
