package io.github.viveksadhu9725.helpdesk.ticket;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.viveksadhu9725.helpdesk.IntegrationTest;
import io.github.viveksadhu9725.helpdesk.TestUsers;
import io.github.viveksadhu9725.helpdesk.common.error.ConflictException;
import io.github.viveksadhu9725.helpdesk.user.Role;
import io.github.viveksadhu9725.helpdesk.user.User;

/**
 * Two people work on the same ticket at the same moment, against the real database. Of two changes
 * exactly one may win, and the other one must be told. Comments don't compete: they wait their turn.
 */
@IntegrationTest
class TicketConcurrencyTest {

	@Autowired
	private MockMvcTester mvc;

	@Autowired
	private TestUsers testUsers;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private TransactionTemplate transactions;

	@Autowired
	private SlaBreachService breaches;

	@Autowired
	private TicketAutoCloseService autoClose;

	private User first;

	private User second;

	private User customer;

	private long ticketId;

	@BeforeEach
	void anOpenTicketAndTwoAgents() {
		first = testUsers.create(Role.AGENT);
		second = testUsers.create(Role.AGENT);
		customer = testUsers.create(Role.CUSTOMER);
		ticketId = new TicketRows(jdbc).insert(customer.getId(), Map.of());
	}

	@Test
	void twoAgentsTakingTheSameTicket() throws Exception {
		assertOnlyTheFirstWins(assignTo(first, first), assignTo(second, second));

		assertThat(column("assignee_id")).isEqualTo(first.getId());
	}

	/** Admins may replace an assignee, so only the version check stops the second one here. */
	@Test
	void twoAdminsAssigningDifferentAgents() throws Exception {
		assertOnlyTheFirstWins(assignTo(testUsers.create(Role.ADMIN), first),
				assignTo(testUsers.create(Role.ADMIN), second));

		assertThat(column("assignee_id")).isEqualTo(first.getId());
	}

	@Test
	void twoAgentsStartingTheSameTicket() throws Exception {
		assertOnlyTheFirstWins(moveTo(first, "IN_PROGRESS"), moveTo(second, "IN_PROGRESS"));

		assertThat(column("assignee_id")).isEqualTo(first.getId());
	}

	/** Both moves are allowed from OPEN. Without the check the customer's cancellation would be undone. */
	@Test
	void theCustomerCancelsWhileAnAgentStarts() throws Exception {
		assertOnlyTheFirstWins(moveTo(customer, "CLOSED"), moveTo(first, "IN_PROGRESS"));

		assertThat(column("status")).isEqualTo("CLOSED");
		assertThat(column("assignee_id")).isNull();
	}

	@Test
	void twoUpdatesBasedOnTheSameVersion() throws Exception {
		assertOnlyTheFirstWins(change(first, HttpMethod.PATCH, "", "{\"priority\": \"HIGH\", \"version\": 0}"),
				change(second, HttpMethod.PATCH, "", "{\"priority\": \"LOW\", \"version\": 0}"));

		assertThat(column("priority")).isEqualTo("HIGH");
	}

	@Test
	void twoEscalationsRaiseThePriorityOnce() throws Exception {
		String body = "{\"reason\": \"Still no answer.\"}";
		assertOnlyTheFirstWins(change(customer, HttpMethod.POST, "/escalate", body),
				change(customer, HttpMethod.POST, "/escalate", body));

		assertThat(column("priority")).isEqualTo("HIGH");
	}

	// --- comments ---

	@Test
	void twoFirstAnswersAreBothSavedAndTheEarlierOneCounts() throws Exception {
		Race race = race(comment(first, "We are on it."), comment(second, "Me too."));

		assertThat(race.first()).hasStatus(201);
		assertThat(race.second()).hasStatus(201);
		assertThat(comments()).containsExactly("We are on it.", "Me too.");
		assertThat(jdbc.queryForObject("select max(created_at) from ticket_comments where ticket_id = ?",
				Timestamp.class, ticketId).toInstant())
			.as("a comment that waited is dated after the one it waited for")
			.isAfterOrEqualTo(race.released());
		assertThat(column("first_responded_at")).isEqualTo(jdbc.queryForMap(
				"select created_at from ticket_comments where ticket_id = ? and author_id = ?", ticketId, first.getId())
			.get("created_at"));
	}

	/** The agent has not read the answer yet, so the ticket must not be resolved over it. */
	@Test
	void theCustomerAnswersWhileAnAgentResolves() throws Exception {
		set("status = 'WAITING_ON_CUSTOMER'");

		Race race = race(comment(customer, "Here is the photo."), moveTo(first, "RESOLVED"));

		assertThat(race.first()).hasStatus(201);
		assertLostTheRace(race.second());
		assertThat(column("status")).isEqualTo("IN_PROGRESS");
		assertThat(column("resolved_at")).isNull();
	}

	@Test
	void anAgentResolvesWhileTheCustomerAnswers() throws Exception {
		set("status = 'WAITING_ON_CUSTOMER'");

		Race race = race(moveTo(first, "RESOLVED"), comment(customer, "Here is the photo."));

		assertThat(race.first()).hasStatusOk();
		assertThat(race.second()).hasStatus(201);
		assertThat(column("status")).as("the answer saw the new status and did not wake the ticket")
			.isEqualTo("RESOLVED");
		assertThat(column("resolved_at")).isNotNull();
		assertThat(comments()).containsExactly("Here is the photo.");
	}

	@Test
	void theTicketIsClosedWhileSomeoneComments() throws Exception {
		Race race = race(moveTo(customer, "CLOSED"), comment(first, "We are on it."));

		assertThat(race.first()).hasStatusOk();
		assertThat(race.second()).hasStatus(409);
		assertThat(race.second()).bodyJson().extractingPath("$.detail").isEqualTo(TicketCommentService.CLOSED);
		assertThat(comments()).isEmpty();
		assertThat(column("first_responded_at")).isNull();
	}

	/** A comment that changes nothing on the ticket does not get in the way of one that does. */
	@Test
	void theCustomerSaysSomethingWhileAnAgentStarts() throws Exception {
		Race race = race(comment(customer, "Hello?"), moveTo(first, "IN_PROGRESS"));

		assertThat(race.first()).hasStatus(201);
		assertThat(race.second()).hasStatusOk();
		assertThat(column("status")).isEqualTo("IN_PROGRESS");
		assertThat(comments()).containsExactly("Hello?");
	}

	@Test
	void theNoteOfAStatusChangeThatLostIsNotSaved() throws Exception {
		Race race = race(moveTo(customer, "CLOSED"), change(first, HttpMethod.POST, "/status",
				"{\"status\": \"IN_PROGRESS\", \"note\": \"On it.\"}"));

		assertThat(race.first()).hasStatusOk();
		assertLostTheRace(race.second());
		assertThat(comments()).isEmpty();
	}

	// --- the jobs ---

	@Test
	void anAgentStartsWhileTheJobMarksTheMissedDeadline() throws Exception {
		set("first_response_due_at = now() - interval '1 hour', resolution_due_at = now() + interval '1 day'");

		Race race = race(job(() -> breaches.check(ticketId)), moveTo(first, "IN_PROGRESS"));

		assertLostTheRace(race.second());
		assertThat(column("first_response_breached")).isEqualTo(true);
		assertThat(column("status")).isEqualTo("OPEN");
		assertThat(column("version")).isEqualTo(1L);
	}

	/** The customer is told, so the text is not lost without a word. */
	@Test
	void theCustomerRepliesWhileTheJobClosesTheTicket() throws Exception {
		set("status = 'RESOLVED', created_at = now() - interval '5 days', resolved_at = now() - interval '4 days'");

		Race race = race(job(() -> autoClose.close(ticketId, 3)), comment(customer, "Still broken."));

		assertThat(race.second()).hasStatus(409);
		assertThat(race.second()).bodyJson().extractingPath("$.detail").isEqualTo(TicketCommentService.CLOSED);
		assertThat(column("status")).isEqualTo("CLOSED");
		assertThat(comments()).hasSize(1).doesNotContain("Still broken.");
	}

	/** Without any orchestration, started together; repeated because timing varies. */
	@RepeatedTest(5)
	void parallelTakesHaveExactlyOneWinner() throws Exception {
		CountDownLatch start = new CountDownLatch(1);
		ExecutorService threads = Executors.newFixedThreadPool(2);
		try {
			Future<MvcTestResult> a = threads.submit(startingAt(start, assignTo(first, first)));
			Future<MvcTestResult> b = threads.submit(startingAt(start, assignTo(second, second)));
			start.countDown();

			int statusA = a.get(30, TimeUnit.SECONDS).getResponse().getStatus();
			int statusB = b.get(30, TimeUnit.SECONDS).getResponse().getStatus();
			assertThat(List.of(statusA, statusB)).containsExactlyInAnyOrder(200, 409);
			assertThat(column("assignee_id")).isEqualTo(statusA == 200 ? first.getId() : second.getId());
		}
		finally {
			threads.shutdownNow();
		}
	}

	/** The loser's update finds a newer version and must be answered with 409 CONFLICT. */
	private void assertOnlyTheFirstWins(Callable<MvcTestResult> winner, Callable<MvcTestResult> loser)
			throws Exception {
		Race race = race(winner, loser);

		assertThat(race.first()).hasStatusOk();
		assertLostTheRace(race.second());
		assertThat(column("version")).isEqualTo(1L);
	}

	private static void assertLostTheRace(MvcTestResult result) {
		assertThat(result).hasStatus(409);
		assertThat(result).bodyJson().extractingPath("$.code").isEqualTo("CONFLICT");
		// Not "already taken" or "already escalated": the loser must not have seen the winner's change.
		assertThat(result).bodyJson().extractingPath("$.detail").isEqualTo(ConflictException.CHANGED_MEANWHILE);
	}

	/** @param released when the second request could go on */
	private record Race(MvcTestResult first, MvcTestResult second, Instant released) {
	}

	/**
	 * Holds the first request's transaction open (row written, not committed) until the second
	 * request, which can't see that change yet, waits for the same row. Then the first one commits.
	 */
	private Race race(Callable<MvcTestResult> firstRequest, Callable<MvcTestResult> secondRequest) throws Exception {
		CountDownLatch applied = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		ExecutorService threads = Executors.newFixedThreadPool(2);
		try {
			Future<MvcTestResult> one = threads.submit(() -> transactions.execute(status -> {
				MvcTestResult result = call(firstRequest);
				applied.countDown();
				await(release);
				return result;
			}));
			assertThat(applied.await(30, TimeUnit.SECONDS)).isTrue();
			Future<MvcTestResult> two = threads.submit(secondRequest);
			waitUntilDoneOrWaitingForALock(two);
			assertThat(two.isDone()).as("the second request must have waited for the first one").isFalse();
			Instant released = Instant.now().truncatedTo(ChronoUnit.MICROS);
			release.countDown();

			return new Race(one.get(30, TimeUnit.SECONDS), two.get(30, TimeUnit.SECONDS), released);
		}
		finally {
			release.countDown();
			threads.shutdownNow();
		}
	}

	/** A job has no response. */
	private static Callable<MvcTestResult> job(Supplier<List<TicketBatch.Outcome>> job) {
		return () -> {
			assertThat(job.get()).isNotEmpty().doesNotContain(TicketBatch.Outcome.BUSY);
			return null;
		};
	}

	private Callable<MvcTestResult> assignTo(User actor, User assignee) {
		return change(actor, HttpMethod.POST, "/assign", "{\"assigneeId\": " + assignee.getId() + "}");
	}

	private Callable<MvcTestResult> moveTo(User actor, String status) {
		return change(actor, HttpMethod.POST, "/status", "{\"status\": \"" + status + "\"}");
	}

	private Callable<MvcTestResult> comment(User author, String text) {
		return change(author, HttpMethod.POST, "/comments", "{\"body\": \"" + text + "\"}");
	}

	private List<String> comments() {
		return jdbc.queryForList("select body from ticket_comments where ticket_id = ? order by id", String.class,
				ticketId);
	}

	private void set(String assignment) {
		jdbc.update("update tickets set " + assignment + " where id = ?", ticketId);
	}

	private Callable<MvcTestResult> change(User actor, HttpMethod method, String path, String body) {
		String token = testUsers.bearer(actor);
		return () -> mvc.method(method)
			.uri("/api/v1/tickets/" + ticketId + path)
			.header(HttpHeaders.AUTHORIZATION, token)
			.contentType(MediaType.APPLICATION_JSON)
			.content(body)
			.exchange();
	}

	private Object column(String name) {
		return jdbc.queryForMap("select * from tickets where id = ?", ticketId).get(name);
	}

	private static Callable<MvcTestResult> startingAt(CountDownLatch start, Callable<MvcTestResult> task) {
		return () -> {
			start.await();
			return task.call();
		};
	}

	private static MvcTestResult call(Callable<MvcTestResult> task) {
		try {
			return task.call();
		}
		catch (Exception ex) {
			throw new IllegalStateException(ex);
		}
	}

	private void waitUntilDoneOrWaitingForALock(Future<?> task) throws InterruptedException {
		for (int i = 0; i < 200; i++) {
			Integer waiting = jdbc.queryForObject("select count(*) from pg_stat_activity "
					+ "where wait_event_type = 'Lock' and datname = current_database()", Integer.class);
			if (task.isDone() || (waiting != null && waiting > 0)) {
				return;
			}
			Thread.sleep(50);
		}
		throw new AssertionError("The second change neither finished nor waited for a lock");
	}

	private static void await(CountDownLatch latch) {
		try {
			if (!latch.await(30, TimeUnit.SECONDS)) {
				throw new IllegalStateException("Test timed out waiting for the release");
			}
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException(ex);
		}
	}

}
