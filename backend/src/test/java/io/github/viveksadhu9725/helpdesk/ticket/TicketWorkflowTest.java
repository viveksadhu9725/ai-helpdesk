package io.github.viveksadhu9725.helpdesk.ticket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.test.util.ReflectionTestUtils;

import io.github.viveksadhu9725.helpdesk.MutableClock;
import io.github.viveksadhu9725.helpdesk.category.CategoryRepository;
import io.github.viveksadhu9725.helpdesk.common.error.InvalidStatusTransitionException;
import io.github.viveksadhu9725.helpdesk.settings.SettingKey;
import io.github.viveksadhu9725.helpdesk.settings.SettingsService;
import io.github.viveksadhu9725.helpdesk.sla.Priority;
import io.github.viveksadhu9725.helpdesk.sla.SlaDueTimes;
import io.github.viveksadhu9725.helpdesk.sla.SlaPolicyService;
import io.github.viveksadhu9725.helpdesk.ticket.dto.ChangeStatusRequest;
import io.github.viveksadhu9725.helpdesk.ticket.dto.CreateCommentRequest;
import io.github.viveksadhu9725.helpdesk.ticket.dto.EscalateTicketRequest;
import io.github.viveksadhu9725.helpdesk.ticket.dto.TicketResponse;
import io.github.viveksadhu9725.helpdesk.ticket.dto.UpdateTicketRequest;
import io.github.viveksadhu9725.helpdesk.user.Role;
import io.github.viveksadhu9725.helpdesk.user.User;
import io.github.viveksadhu9725.helpdesk.user.UserAccess;
import io.github.viveksadhu9725.helpdesk.user.UserRepository;

/** What a change does to the times, the assignee and the breach marks of a ticket, to the exact moment. */
class TicketWorkflowTest {

	private static final Instant CREATED = Instant.parse("2026-12-07T10:00:00Z");

	private static final long CUSTOMER = 10L;

	private static final long AGENT = 20L;

	private static final long ADMIN = 30L;

	private static final long TICKET = 1001L;

	private final MutableClock clock = new MutableClock(CREATED);

	private final TicketRepository tickets = mock(TicketRepository.class);

	private final UserRepository users = mock(UserRepository.class);

	private final SlaPolicyService slaPolicies = mock(SlaPolicyService.class);

	private final SettingsService settings = mock(SettingsService.class);

	private final TicketService service = new TicketService(tickets, mock(TicketCommentRepository.class),
			mock(CategoryRepository.class), users, new UserAccess(users), slaPolicies, settings, clock);

	private Ticket ticket;

	@BeforeEach
	void anOpenTicket() {
		User customer = stored(CUSTOMER, Role.CUSTOMER);
		stored(AGENT, Role.AGENT);
		stored(ADMIN, Role.ADMIN);
		// Due after 8/24 hours (LOW), 4/12 (MEDIUM), 2/6 (HIGH) and 1/3 (URGENT).
		when(slaPolicies.dueTimes(any(Priority.class), any(Instant.class))).thenAnswer(invocation -> {
			int level = invocation.<Priority>getArgument(0).ordinal();
			Instant from = invocation.getArgument(1);
			return new SlaDueTimes(from.plus(Duration.ofHours(8 >> level)), from.plus(Duration.ofHours(24 >> level)));
		});
		ticket = new Ticket("Wi-Fi is down", "No network since morning.", Priority.MEDIUM, null, customer, customer,
				CREATED, slaPolicies.dueTimes(Priority.MEDIUM, CREATED));
		ReflectionTestUtils.setField(ticket, "id", TICKET);
		when(tickets.findWithDetailsById(TICKET)).thenReturn(Optional.of(ticket));
		when(tickets.findByIdAndCustomerId(TICKET, CUSTOMER)).thenReturn(Optional.of(ticket));
		when(tickets.saveAndFlush(any(Ticket.class))).thenAnswer(invocation -> invocation.getArgument(0));
		when(settings.getInt(SettingKey.REOPEN_WINDOW_DAYS)).thenReturn(3);
	}

	// --- side effects ---

	/** The ticket starts resolved at 11:00 where that fits, and the step is taken at 12:00. */
	@ParameterizedTest(name = "{2}: {0} -> {1}")
	@CsvSource(nullValues = "-", textBlock = """
			# from,             to,                  actor, assignee, resolved, closed, responded
			OPEN,                IN_PROGRESS,         20,    20,       -,        -,      12
			OPEN,                CLOSED,              10,    -,        -,        12,     -
			OPEN,                CLOSED,              30,    -,        -,        12,     12
			IN_PROGRESS,         WAITING_ON_CUSTOMER, 20,    -,        -,        -,      12
			IN_PROGRESS,         RESOLVED,            20,    -,        12,       -,      12
			WAITING_ON_CUSTOMER, IN_PROGRESS,         20,    -,        -,        -,      12
			WAITING_ON_CUSTOMER, RESOLVED,            20,    -,        12,       -,      12
			RESOLVED,            IN_PROGRESS,         10,    -,        -,        -,      -
			RESOLVED,            IN_PROGRESS,         20,    -,        -,        -,      12
			RESOLVED,            CLOSED,              10,    -,        11,       12,     -
			RESOLVED,            CLOSED,              30,    -,        11,       12,     12
			""")
	void everyStepHasExactlyItsSideEffects(TicketStatus from, TicketStatus to, long actor, Long assignee,
			Integer resolved, Integer closed, Integer responded) {
		startIn(from);
		clock.setInstant(at(12));

		TicketResponse changed = move(actor, to);

		assertThat(changed.status()).isEqualTo(to);
		assertThat(changed.assignee() == null ? null : changed.assignee().id()).isEqualTo(assignee);
		assertThat(changed.resolvedAt()).isEqualTo(at(resolved));
		assertThat(changed.closedAt()).isEqualTo(at(closed));
		assertThat(changed.firstRespondedAt()).isEqualTo(at(responded));
	}

	@Test
	void startingATicketKeepsItsAssignee() {
		User colleague = stored(21L, Role.AGENT);
		ticket.assignTo(colleague, colleague, CREATED);

		assertThat(move(AGENT, TicketStatus.IN_PROGRESS).assignee().id()).isEqualTo(21L);
	}

	@Test
	void theFirstResponseIsRecordedOnlyOnce() {
		clock.setInstant(at(11));
		move(AGENT, TicketStatus.IN_PROGRESS);
		clock.setInstant(at(12));

		assertThat(move(ADMIN, TicketStatus.RESOLVED).firstRespondedAt()).isEqualTo(at(11));
	}

	// --- reopen window ---

	@Test
	void aCustomerCanReopenUntilTheLastMomentOfTheWindow() {
		startIn(TicketStatus.RESOLVED);
		clock.setInstant(at(11).plus(Duration.ofDays(3)));

		assertThat(move(CUSTOMER, TicketStatus.IN_PROGRESS).status()).isEqualTo(TicketStatus.IN_PROGRESS);
	}

	@Test
	void aCustomerCannotReopenAMomentAfterTheWindow() {
		startIn(TicketStatus.RESOLVED);
		clock.setInstant(at(11).plus(Duration.ofDays(3)).plusNanos(1000));

		assertThatExceptionOfType(InvalidStatusTransitionException.class)
			.isThrownBy(() -> move(CUSTOMER, TicketStatus.IN_PROGRESS))
			.withMessageContaining("within 3 days");
		assertThat(ticket.getStatus()).isEqualTo(TicketStatus.RESOLVED);
		assertThat(ticket.getResolvedAt()).isEqualTo(at(11));
	}

	@Test
	void theWindowDoesNotStopACustomerFromConfirming() {
		startIn(TicketStatus.RESOLVED);
		clock.setInstant(at(11).plus(Duration.ofDays(100)));

		assertThat(move(CUSTOMER, TicketStatus.CLOSED).status()).isEqualTo(TicketStatus.CLOSED);
	}

	// --- priority, due times and breach marks ---

	@Test
	void aNewPriorityCountsItsDueTimesFromTheCreation() {
		clock.setInstant(at(15));

		TicketResponse changed = changePriority(Priority.URGENT);

		assertThat(changed.firstResponseDueAt()).isEqualTo(at(11));
		assertThat(changed.resolutionDueAt()).isEqualTo(at(13));
		assertThat(changed.firstResponseBreached()).as("only the breach job sets marks").isFalse();
		assertThat(changed.resolutionBreached()).as("only the breach job sets marks").isFalse();
		assertThat(changed.firstRespondedAt()).as("the customer has not heard anything yet").isNull();
	}

	@Test
	void theSamePriorityKeepsTheDueTimes() {
		SlaDueTimes old = new SlaDueTimes(at(20), at(21));
		ticket.changePriority(Priority.MEDIUM, old, null, CREATED);

		assertThat(changePriority(Priority.MEDIUM).firstResponseDueAt()).isEqualTo(at(20));
	}

	/** LOW is due at 18:00 and at 10:00 the next day (34). */
	@ParameterizedTest
	@CsvSource({ "17, false, false", "18, true, false", "33, true, false", "34, true, true" })
	void aBreachMarkGoesOnlyWhenItsNewDueTimeIsStillAhead(int now, boolean firstResponse, boolean resolution) {
		ReflectionTestUtils.setField(ticket, "firstResponseBreached", true);
		ReflectionTestUtils.setField(ticket, "resolutionBreached", true);
		clock.setInstant(at(now));

		TicketResponse changed = changePriority(Priority.LOW);

		assertThat(changed.firstResponseBreached()).isEqualTo(firstResponse);
		assertThat(changed.resolutionBreached()).isEqualTo(resolution);
	}

	@ParameterizedTest
	@EnumSource(Priority.class)
	void escalatingRaisesThePriorityOneLevel(Priority before) {
		ticket.changePriority(before, slaPolicies.dueTimes(before, CREATED), null, CREATED);
		clock.setInstant(at(11));

		TicketResponse escalated = service.escalate(CUSTOMER, TICKET, new EscalateTicketRequest("Still no answer."));

		assertThat(escalated.priority()).isEqualTo(before.oneLevelUp());
		assertThat(escalated.resolutionDueAt())
			.isEqualTo(slaPolicies.dueTimes(before.oneLevelUp(), CREATED).resolutionDueAt());
		assertThat(escalated.escalatedAt()).isEqualTo(at(11));
		assertThat(escalated.firstRespondedAt()).isNull();
	}

	/** Otherwise a policy relaxed in the meantime would give the team more time because of the escalation. */
	@Test
	void escalatingAnUrgentTicketKeepsItsDueTimesAndBreachMarks() {
		ticket.changePriority(Priority.URGENT, new SlaDueTimes(at(10), at(11)), null, CREATED);
		ReflectionTestUtils.setField(ticket, "resolutionBreached", true);
		clock.setInstant(at(12));

		TicketResponse escalated = service.escalate(CUSTOMER, TICKET, new EscalateTicketRequest("Still no answer."));

		assertThat(escalated.resolutionDueAt()).isEqualTo(at(11));
		assertThat(escalated.resolutionBreached()).isTrue();
		assertThat(escalated.escalatedAt()).isEqualTo(at(12));
	}

	@Test
	void aFormerCustomerActsAsStaffOnTheirOwnOldTicket() {
		ReflectionTestUtils.setField(ticket.getCustomer(), "role", Role.AGENT);
		assertThat(TicketActor.of(ticket.getCustomer(), ticket)).isEqualTo(TicketActor.AGENT);

		ReflectionTestUtils.setField(ticket.getCustomer(), "role", Role.ADMIN);
		assertThat(TicketActor.of(ticket.getCustomer(), ticket)).isEqualTo(TicketActor.ADMIN);
	}

	@Test
	void customerTextIsLeftOutOfLogs() {
		assertThat(new EscalateTicketRequest("A secret reason").toString()).doesNotContain("secret");
		assertThat(new CreateCommentRequest("A secret text", true).toString()).doesNotContain("secret");
		assertThat(new TicketComment(ticket, ticket.getCustomer(), "A secret text", false, CREATED).toString())
			.doesNotContain("secret");
		assertThat(new ChangeStatusRequest(TicketStatus.CLOSED, "A secret note", null).toString()).doesNotContain("secret");
		assertThat(new UpdateTicketRequest("A secret title", "A secret text", null, 3L, 0L).toString())
			.contains("categoryId=3")
			.doesNotContain("secret");
	}

	/** A moment on the day of the creation, or later for hours from 24 on. Null stays null. */
	private static Instant at(Integer hour) {
		return hour == null ? null : Instant.parse("2026-12-07T00:00:00Z").plus(Duration.ofHours(hour));
	}

	private void startIn(TicketStatus status) {
		ReflectionTestUtils.setField(ticket, "status", status);
		if (status == TicketStatus.RESOLVED) {
			ReflectionTestUtils.setField(ticket, "resolvedAt", at(11));
		}
	}

	private TicketResponse move(long actor, TicketStatus to) {
		return service.changeStatus(actor, TICKET, new ChangeStatusRequest(to, null, null));
	}

	private TicketResponse changePriority(Priority priority) {
		return service.update(AGENT, TICKET, new UpdateTicketRequest(null, null, priority, null, 0L));
	}

	private User stored(long id, Role role) {
		User user = new User("user" + id + "@example.com", "hash", "User " + id, role);
		ReflectionTestUtils.setField(user, "id", id);
		when(users.findById(id)).thenReturn(Optional.of(user));
		return user;
	}

}
