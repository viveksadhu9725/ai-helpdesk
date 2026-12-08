package io.github.viveksadhu9725.helpdesk.ticket;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.viveksadhu9725.helpdesk.IntegrationTest;
import io.github.viveksadhu9725.helpdesk.MutableClock;
import io.github.viveksadhu9725.helpdesk.TestUsers;
import io.github.viveksadhu9725.helpdesk.settings.SettingsService;
import io.github.viveksadhu9725.helpdesk.settings.dto.UpdateSettingRequest;
import io.github.viveksadhu9725.helpdesk.sla.Priority;
import io.github.viveksadhu9725.helpdesk.ticket.TicketBatch.Outcome;
import io.github.viveksadhu9725.helpdesk.ticket.TicketBatch.Summary;
import io.github.viveksadhu9725.helpdesk.ticket.dto.ChangeStatusRequest;
import io.github.viveksadhu9725.helpdesk.ticket.dto.CommentResponse;
import io.github.viveksadhu9725.helpdesk.ticket.dto.CreateCommentRequest;
import io.github.viveksadhu9725.helpdesk.ticket.dto.CreateTicketRequest;
import io.github.viveksadhu9725.helpdesk.ticket.dto.EscalateTicketRequest;
import io.github.viveksadhu9725.helpdesk.ticket.dto.TicketResponse;
import io.github.viveksadhu9725.helpdesk.user.Role;
import io.github.viveksadhu9725.helpdesk.user.User;

/**
 * The jobs that watch the tickets, with the real services and database. The test moves the clock and
 * starts the jobs itself. Pages of two, so most tests with several tickets need more than one.
 *
 * <p>The clock makes this a context of its own with its own database, so no other test's tickets are
 * in the way.
 */
@IntegrationTest
@Import(TicketJobsTest.ClockConfiguration.class)
@TestPropertySource(properties = "helpdesk.jobs.page-size=2")
class TicketJobsTest {

	private static final Instant START = Instant.parse("2026-12-08T09:00:00Z");

	private static final Duration MOMENT = Duration.ofNanos(1000);

	@TestConfiguration(proxyBeanMethods = false)
	static class ClockConfiguration {

		@Bean
		@Primary
		MutableClock testClock() {
			return new MutableClock(START);
		}

	}

	@Autowired
	private SlaBreachJob breachJob;

	@Autowired
	private TicketAutoCloseJob autoCloseJob;

	@Autowired
	private TicketService tickets;

	@Autowired
	private TicketCommentService comments;

	@Autowired
	private SettingsService settings;

	@Autowired
	private TestUsers testUsers;

	@Autowired
	private MutableClock clock;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private TransactionTemplate transactions;

	private User customer;

	private User agent;

	@BeforeEach
	void noTickets() {
		jdbc.update("delete from tickets");
		jdbc.update("delete from app_settings");
		clock.setInstant(START);
		customer = testUsers.create(Role.CUSTOMER);
		agent = testUsers.create(Role.AGENT);
	}

	@AfterEach
	void nothingIsBroken() {
		jdbc.execute("alter table ticket_events drop constraint if exists broken_on_purpose");
	}

	// --- breaches ---

	/** The seeded policies, in minutes. */
	@ParameterizedTest
	@CsvSource({ "LOW, 1440, 7200", "MEDIUM, 480, 4320", "HIGH, 120, 1440", "URGENT, 30, 240" })
	void theJobMarksAMissedFirstResponseAtItsExactMoment(Priority priority, int firstResponse, int resolution) {
		long id = create(priority);
		assertThat(tickets.get(agent.getId(), id).firstResponseDueAt()).isEqualTo(minutes(firstResponse));
		assertThat(tickets.get(agent.getId(), id).resolutionDueAt()).isEqualTo(minutes(resolution));

		clock.setInstant(minutes(firstResponse).minus(MOMENT));
		assertThat(breachJob.run().orElseThrow().checked()).isZero();
		clock.setInstant(minutes(firstResponse));
		assertThat(breachJob.run().orElseThrow().count(Outcome.BREACHED)).isEqualTo(1);

		assertThat(marks(id)).isEqualTo("true/false");
	}

	@Test
	void theJobMarksAMissedSolutionAtItsExactMoment() {
		long id = create(Priority.MEDIUM);
		comment(agent, id);

		clock.setInstant(minutes(4320).minus(MOMENT));
		assertThat(breachJob.run().orElseThrow().checked()).isZero();
		clock.setInstant(minutes(4320));
		breachJob.run();

		assertThat(marks(id)).isEqualTo("false/true");
		assertThat(events(id, 2)).containsExactly("SLA_BREACHED null RESOLUTION by system",
				"ESCALATED null null by system", "PRIORITY_CHANGED MEDIUM HIGH by system");
	}

	@Test
	void aBreachRaisesThePriorityAndCountsTheDeadlinesAgain() {
		long id = create(Priority.MEDIUM);
		clock.setInstant(minutes(480));

		assertThat(summary(breachJob.run())).isEqualTo("checked 1, breached 1, escalated 1, busy 0, failed 0");

		TicketResponse ticket = tickets.get(agent.getId(), id);
		assertThat(ticket.priority()).isEqualTo(Priority.HIGH);
		assertThat(ticket.firstResponseDueAt()).isEqualTo(minutes(120));
		assertThat(ticket.resolutionDueAt()).isEqualTo(minutes(1440));
		assertThat(events(id, 1)).containsExactly("SLA_BREACHED null FIRST_RESPONSE by system",
				"ESCALATED null null by system", "PRIORITY_CHANGED MEDIUM HIGH by system");
	}

	@Test
	void aBreachDoesNotUseUpTheCustomersEscalation() {
		long id = create(Priority.LOW);
		clock.setInstant(minutes(1440));
		breachJob.run();

		TicketResponse ticket = tickets.escalate(customer.getId(), id, new EscalateTicketRequest("Still no answer."));

		assertThat(ticket.priority()).isEqualTo(Priority.HIGH);
	}

	@Test
	void anUrgentTicketIsMarkedButCannotBeRaised() {
		long id = create(Priority.URGENT);
		clock.setInstant(minutes(30));

		assertThat(summary(breachJob.run())).isEqualTo("checked 1, breached 1, escalated 0, busy 0, failed 0");

		assertThat(events(id, 1)).containsExactly("SLA_BREACHED null FIRST_RESPONSE by system");
	}

	/** For example after the application was down. The result is the same as with a run in between. */
	@Test
	void twoMissedDeadlinesRaiseThePriorityTwice() {
		long id = create(Priority.LOW);
		clock.setInstant(minutes(7200));

		assertThat(summary(breachJob.run())).isEqualTo("checked 1, breached 2, escalated 2, busy 0, failed 0");

		assertThat(tickets.get(agent.getId(), id).priority()).isEqualTo(Priority.HIGH);
		clock.advance(Duration.ofMinutes(1));
		assertThat(breachJob.run().orElseThrow().checked()).as("a second run finds nothing").isZero();
	}

	/** The solution was due after three days. With the higher priority it is one day, which is now. */
	@Test
	void aRaisedPriorityCanMakeTheSecondDeadlineMissedAsWell() {
		long id = create(Priority.MEDIUM);
		clock.setInstant(minutes(1440));

		assertThat(summary(breachJob.run())).isEqualTo("checked 1, breached 2, escalated 2, busy 0, failed 0");

		assertThat(marks(id)).isEqualTo("true/true");
		assertThat(events(id, 1)).containsExactly("SLA_BREACHED null FIRST_RESPONSE by system",
				"ESCALATED null null by system", "PRIORITY_CHANGED MEDIUM HIGH by system",
				"SLA_BREACHED null RESOLUTION by system", "ESCALATED null null by system",
				"PRIORITY_CHANGED HIGH URGENT by system");
	}

	/** Resolved in time, but the solution did not hold. */
	@Test
	void aReopenedTicketKeepsItsDueTimesAndCanMissThem() {
		long id = resolved();
		clock.setInstant(minutes(4320));
		move(customer, id, TicketStatus.IN_PROGRESS);
		assertThat(tickets.get(agent.getId(), id).resolutionDueAt()).isEqualTo(minutes(4320));
		assertThat(marks(id)).isEqualTo("false/false");

		breachJob.run();

		assertThat(marks(id)).isEqualTo("false/true");
		move(agent, id, TicketStatus.RESOLVED);
		move(customer, id, TicketStatus.IN_PROGRESS);
		assertThat(breachJob.run().orElseThrow().checked()).as("missed only once").isZero();
	}

	@Test
	void theSearchesReturnOnePageAtATime(@Autowired SlaBreachService breaches,
			@Autowired TicketAutoCloseService autoClose) {
		List<Long> overdue = List.of(create(Priority.MEDIUM), create(Priority.MEDIUM), create(Priority.MEDIUM));
		List<Long> forgotten = List.of(resolved(), resolved(), resolved());
		clock.advance(Duration.ofDays(3));

		assertThat(breaches.findOverdue(0, 2)).isEqualTo(overdue.subList(0, 2));
		assertThat(breaches.findOverdue(overdue.get(1), 2)).isEqualTo(overdue.subList(2, 3));
		assertThat(autoClose.findForgotten(3, 0, 2)).isEqualTo(forgotten.subList(0, 2));
		assertThat(autoClose.findForgotten(3, forgotten.get(1), 2)).isEqualTo(forgotten.subList(2, 3));
	}

	@Test
	void aSecondRunChangesNothing() {
		long id = create(Priority.MEDIUM);
		clock.setInstant(minutes(480));
		breachJob.run();
		List<String> history = events(id, 0);

		clock.advance(Duration.ofMinutes(1));
		assertThat(breachJob.run().orElseThrow().checked()).isZero();

		assertThat(events(id, 0)).isEqualTo(history);
	}

	@ParameterizedTest
	@EnumSource(TicketStatus.class)
	void onlyTicketsThatStillNeedWorkAreMarked(TicketStatus status) {
		long id = create(Priority.MEDIUM);
		jdbc.update("update tickets set status = ? where id = ?", status.name(), id);
		clock.setInstant(minutes(10_000));

		breachJob.run();

		boolean finished = status == TicketStatus.RESOLVED || status == TicketStatus.CLOSED;
		assertThat(marks(id)).isEqualTo(finished ? "false/false" : "true/true");
	}

	@Test
	void breachedTicketsAreFoundByTheFilter() {
		long id = create(Priority.URGENT);
		create(Priority.LOW);
		clock.setInstant(minutes(30));
		breachJob.run();

		TicketFilter breached = new TicketFilter(Set.of(), Set.of(), null, null, null, null, true, null, null, null);
		assertThat(tickets.list(agent.getId(), breached, PageRequest.of(0, 20, Sort.by("createdAt"))).content())
			.extracting(TicketResponse::id)
			.containsExactly(id);
	}

	/** Four tickets in pages of two. The last event of the first one can't be saved. */
	@Test
	void aTicketThatFailsKeepsItsStateAndDoesNotStopTheOthers() {
		long broken = create(Priority.MEDIUM);
		List<Long> others = List.of(create(Priority.URGENT), create(Priority.URGENT), create(Priority.URGENT));
		refuseEvent(broken, TicketEventType.PRIORITY_CHANGED);
		clock.setInstant(minutes(480));

		assertThat(summary(breachJob.run())).isEqualTo("checked 4, breached 6, escalated 0, busy 0, failed 1");

		assertThat(marks(broken)).isEqualTo("false/false");
		assertThat(tickets.get(agent.getId(), broken).priority()).isEqualTo(Priority.MEDIUM);
		assertThat(tickets.get(agent.getId(), broken).firstResponseDueAt()).isEqualTo(minutes(480));
		assertThat(events(broken, 1)).isEmpty();
		assertThat(others).allSatisfy(id -> assertThat(marks(id)).isEqualTo("true/true"));
	}

	/** The job only looks at unanswered tickets, so it would never find this one. */
	@Test
	void aLateAnswerBetweenTwoRunsIsStillABreach() {
		long commented = create(Priority.URGENT);
		long started = create(Priority.URGENT);
		clock.setInstant(minutes(30));

		comment(agent, commented);
		move(agent, started, TicketStatus.IN_PROGRESS);

		assertThat(marks(commented)).isEqualTo("true/false");
		assertThat(marks(started)).isEqualTo("true/false");
		assertThat(events(commented, 1)).containsExactly("COMMENTED null PUBLIC by AGENT",
				"SLA_BREACHED null FIRST_RESPONSE by system");
		assertThat(breachJob.run().orElseThrow().checked()).as("nothing left to do").isZero();
	}

	// --- closing resolved tickets ---

	@Test
	void aResolvedTicketIsClosedAfterTheConfiguredDays() {
		long id = resolved();
		clock.setInstant(START.plus(Duration.ofDays(3)).minus(MOMENT));
		assertThat(autoCloseJob.run().orElseThrow().checked()).isZero();
		clock.setInstant(START.plus(Duration.ofDays(3)));

		assertThat(summary(autoCloseJob.run())).isEqualTo("checked 1, closed 1, busy 0, failed 0");

		TicketResponse ticket = tickets.get(customer.getId(), id);
		assertThat(ticket.status()).isEqualTo(TicketStatus.CLOSED);
		assertThat(ticket.closedAt()).isEqualTo(clock.instant());
		assertThat(events(id, 4)).containsExactly("STATUS_CHANGED RESOLVED CLOSED by system",
				"COMMENTED null PUBLIC by system");
		assertThat(autoCloseJob.run().orElseThrow().checked()).as("a second run finds nothing").isZero();
	}

	@Test
	void theCustomerIsToldWhyTheTicketWasClosed() {
		long id = resolved();
		clock.advance(Duration.ofDays(3));
		autoCloseJob.run();

		CommentResponse comment = onlyComment(id);
		assertThat(comment.author()).isNull();
		assertThat(comment.source()).isEqualTo(CommentSource.SYSTEM);
		assertThat(comment.internal()).isFalse();
		assertThat(comment.body()).isEqualTo("This ticket was closed automatically, because we have not heard from "
				+ "you for 3 days. If you still need help, please create a new ticket.");
	}

	@Test
	void theSettingDecidesHowLongToWait() {
		long id = resolved();
		settings.update(testUsers.create(Role.ADMIN).getId(), "ticket.auto_close_days", new UpdateSettingRequest("1"));
		clock.advance(Duration.ofDays(1));

		autoCloseJob.run();

		assertThat(status(id)).isEqualTo("CLOSED");
		assertThat(onlyComment(id).body()).contains("for 1 day.");
	}

	@Test
	void aTicketStaysResolvedWhileTheCustomerWaitsForAnAnswer() {
		long answered = resolved();
		long quiet = resolved();
		clock.advance(Duration.ofHours(1));
		comment(customer, answered);
		comment(agent, quiet);
		clock.advance(Duration.ofDays(10));

		autoCloseJob.run();

		assertThat(status(answered)).isEqualTo("RESOLVED");
		assertThat(status(quiet)).as("a comment of the team is no reply").isEqualTo("CLOSED");
	}

	/** They get the same time to react to the answer as to the solution. */
	@Test
	void afterAnAnswerOfTheTeamTheTicketIsClosedWhenTheDaysHavePassedAgain() {
		long id = resolved();
		clock.advance(Duration.ofDays(5));
		comment(customer, id);
		clock.advance(Duration.ofDays(5));
		comment(agent, id);
		Instant answered = clock.instant();

		clock.setInstant(answered.plus(Duration.ofDays(3)).minus(MOMENT));
		assertThat(autoCloseJob.run().orElseThrow().checked()).isZero();
		clock.setInstant(answered.plus(Duration.ofDays(3)));
		autoCloseJob.run();

		assertThat(status(id)).isEqualTo("CLOSED");
	}

	@Test
	void anotherCommentOfTheCustomerNeedsAnotherAnswer(@Autowired TicketAutoCloseService autoClose) {
		long id = resolved();
		clock.advance(Duration.ofHours(1));
		comment(customer, id);
		comment(agent, id);
		comment(customer, id);
		clock.advance(Duration.ofDays(10));

		assertThat(autoCloseJob.run().orElseThrow().checked()).isZero();
		assertThat(autoClose.close(id, 3)).isEmpty();
	}

	/** The customer can't read it. */
	@Test
	void anInternalNoteIsNoAnswer(@Autowired TicketAutoCloseService autoClose) {
		long id = resolved();
		clock.advance(Duration.ofHours(1));
		comment(customer, id);
		comments.create(agent.getId(), id, new CreateCommentRequest("Router replaced.", true));
		clock.advance(Duration.ofDays(10));

		assertThat(autoCloseJob.run().orElseThrow().checked()).isZero();
		assertThat(autoClose.close(id, 3)).isEmpty();
	}

	/** A former customer who works for the team now and makes a note on their own old ticket. */
	@Test
	void anInternalNoteIsNoReplyWhoeverWroteIt(@Autowired TicketAutoCloseService autoClose) {
		long id = resolved();
		clock.advance(Duration.ofHours(1));
		jdbc.update("update users set role = 'AGENT' where id = ?", customer.getId());
		comments.create(customer.getId(), id, new CreateCommentRequest("Router replaced.", true));
		clock.advance(Duration.ofDays(3));

		assertThat(autoClose.findForgotten(3, 0, 2)).containsExactly(id);
		assertThat(autoClose.close(id, 3)).containsExactly(Outcome.CLOSED);
	}

	/** What they wrote before it was resolved has been dealt with. */
	@Test
	void anEarlierCommentOfTheCustomerDoesNotCount() {
		long id = create(Priority.MEDIUM);
		comment(customer, id);
		clock.advance(Duration.ofMinutes(1));
		resolve(id);
		clock.advance(Duration.ofDays(3));

		autoCloseJob.run();

		assertThat(status(id)).isEqualTo("CLOSED");
	}

	@ParameterizedTest
	@EnumSource(names = "RESOLVED", mode = EnumSource.Mode.EXCLUDE)
	void onlyResolvedTicketsAreClosed(TicketStatus status) {
		long id = resolved();
		jdbc.update("update tickets set status = ? where id = ?", status.name(), id);
		clock.advance(Duration.ofDays(10));

		assertThat(autoCloseJob.run().orElseThrow().checked()).isZero();

		assertThat(status(id)).isEqualTo(status.name());
	}

	/** The ticket itself is already written when its comment fails. */
	@Test
	void aTicketIsNotClosedWithoutItsComment() {
		long broken = resolved();
		List<Long> others = List.of(resolved(), resolved());
		refuseEvent(broken, TicketEventType.COMMENTED);
		clock.advance(Duration.ofDays(3));

		assertThat(summary(autoCloseJob.run())).isEqualTo("checked 3, closed 2, busy 0, failed 1");

		assertThat(status(broken)).isEqualTo("RESOLVED");
		assertThat(events(broken, 4)).isEmpty();
		assertThat(comments.list(customer.getId(), broken, PageRequest.of(0, 20)).content()).isEmpty();
		assertThat(others).allSatisfy(id -> assertThat(status(id)).isEqualTo("CLOSED"));
	}

	// --- somebody is using the ticket at the same moment ---

	@Test
	void theBreachJobLeavesATicketSomebodyIsAnsweringToTheNextRun() {
		long id = create(Priority.URGENT);
		clock.setInstant(minutes(30));

		Summary during = whileNotYetCommitted(() -> comment(customer, id), breachJob::run);

		assertThat(during.text()).isEqualTo("checked 1, breached 0, escalated 0, busy 1, failed 0");
		assertThat(marks(id)).isEqualTo("false/false");
		assertThat(breachJob.run().orElseThrow().count(Outcome.BREACHED)).isEqualTo(1);
	}

	/** "Still broken" must not be closed over, not even when it arrives during the run. */
	@Test
	void theAutoCloseJobDoesNotCloseOverAReplyThatIsBeingSaved() {
		long id = resolved();
		clock.advance(Duration.ofDays(3));

		Summary during = whileNotYetCommitted(() -> comment(customer, id), autoCloseJob::run);

		assertThat(during.text()).isEqualTo("checked 1, closed 0, busy 1, failed 0");
		assertThat(autoCloseJob.run().orElseThrow().checked()).isZero();
		assertThat(status(id)).isEqualTo("RESOLVED");
	}

	/** The search and the change are two steps, and this happened in between. */
	@Test
	void theJobsCheckAgainBeforeTheyChangeATicket(@Autowired SlaBreachService breaches,
			@Autowired TicketAutoCloseService autoClose) {
		long answered = resolved();
		clock.advance(Duration.ofHours(1));
		comment(customer, answered);
		long tooEarly = resolved();
		long open = create(Priority.LOW);
		clock.advance(Duration.ofDays(3).minus(MOMENT));

		assertThat(autoClose.close(answered, 3)).isEmpty();
		comment(agent, answered);
		assertThat(autoClose.close(answered, 3)).as("answered a moment ago").isEmpty();
		assertThat(autoClose.close(tooEarly, 3)).isEmpty();
		assertThat(autoClose.close(open, 3)).isEmpty();
		assertThat(breaches.check(answered)).isEmpty();
	}

	/** Runs the job on another thread while the transaction of the change is still open. */
	private Summary whileNotYetCommitted(Runnable change, Supplier<Optional<Summary>> job) {
		return transactions.execute(status -> {
			change.run();
			return CompletableFuture.supplyAsync(job).orTimeout(30, TimeUnit.SECONDS).join();
		}).orElseThrow();
	}

	private void refuseEvent(long id, TicketEventType type) {
		jdbc.execute("alter table ticket_events add constraint broken_on_purpose check (ticket_id <> " + id
				+ " or type <> '" + type + "') not valid");
	}

	private long create(Priority priority) {
		long id = tickets
			.create(customer.getId(), new CreateTicketRequest("Wi-Fi is down", "No network since morning.", null, null,
					null))
			.id();
		if (priority != Priority.MEDIUM) {
			Map<String, Object> policy = jdbc.queryForMap("select * from sla_policies where priority = ?",
					priority.name());
			jdbc.update("update tickets set priority = ?, first_response_due_at = ?, resolution_due_at = ? where id = ?",
					priority.name(), due(policy.get("first_response_minutes")), due(policy.get("resolution_minutes")),
					id);
		}
		return id;
	}

	private Timestamp due(Object minutes) {
		return Timestamp.from(clock.instant().plus(Duration.ofMinutes((Integer) minutes)));
	}

	/** With the events CREATED, STATUS_CHANGED, ASSIGNED and STATUS_CHANGED. */
	private long resolved() {
		long id = create(Priority.MEDIUM);
		resolve(id);
		return id;
	}

	private void resolve(long id) {
		move(agent, id, TicketStatus.IN_PROGRESS);
		move(agent, id, TicketStatus.RESOLVED);
	}

	private void move(User actor, long id, TicketStatus to) {
		tickets.changeStatus(actor.getId(), id, new ChangeStatusRequest(to, null, null));
	}

	private void comment(User author, long id) {
		comments.create(author.getId(), id, new CreateCommentRequest("Hello.", false));
	}

	private CommentResponse onlyComment(long id) {
		List<CommentResponse> all = comments.list(customer.getId(), id, PageRequest.of(0, 20)).content();
		assertThat(all).hasSize(1);
		return all.getFirst();
	}

	private static String summary(Optional<Summary> summary) {
		return summary.orElseThrow().text();
	}

	private String marks(long id) {
		return jdbc.queryForObject("select first_response_breached || '/' || resolution_breached from tickets "
				+ "where id = ?", String.class, id);
	}

	private String status(long id) {
		return jdbc.queryForObject("select status from tickets where id = ?", String.class, id);
	}

	/** Type, old value, new value and actor of each event after the first ones. */
	private List<String> events(long id, int skipped) {
		return jdbc.queryForList("select concat_ws(' ', type, coalesce(old_value, 'null'), coalesce(new_value, 'null'), "
				+ "'by', coalesce(actor_role, 'system')) from ticket_events where ticket_id = ? order by id offset ?",
				String.class, id, skipped);
	}

	private static Instant minutes(int afterStart) {
		return START.plus(Duration.ofMinutes(afterStart));
	}

}
