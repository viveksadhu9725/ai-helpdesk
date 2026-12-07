package io.github.viveksadhu9725.helpdesk.ticket;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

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
 * Two people change the same ticket at the same moment, against the real database: exactly one of
 * them may win, and the other one must be told.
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

	/**
	 * Holds the winner's transaction open (row updated, not committed) until the loser, who still
	 * reads the old ticket, waits to update the same row. After the commit the loser's update finds
	 * a newer version and must be answered with 409 CONFLICT.
	 */
	private void assertOnlyTheFirstWins(Callable<MvcTestResult> winner, Callable<MvcTestResult> loser)
			throws Exception {
		CountDownLatch applied = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		ExecutorService threads = Executors.newFixedThreadPool(2);
		try {
			Future<MvcTestResult> won = threads.submit(() -> transactions.execute(status -> {
				MvcTestResult result = call(winner);
				applied.countDown();
				await(release);
				return result;
			}));
			assertThat(applied.await(30, TimeUnit.SECONDS)).isTrue();
			Future<MvcTestResult> lost = threads.submit(loser);
			waitUntilDoneOrWaitingForALock(lost);
			release.countDown();

			assertThat(won.get(30, TimeUnit.SECONDS)).hasStatusOk();
			assertThat(lost.get(30, TimeUnit.SECONDS)).hasStatus(409);
			assertThat(lost.get()).bodyJson().extractingPath("$.code").isEqualTo("CONFLICT");
			// Not "already taken" or "already escalated": the loser must not have seen the winner's change.
			assertThat(lost.get()).bodyJson()
				.extractingPath("$.detail")
				.isEqualTo(ConflictException.CHANGED_MEANWHILE);
			assertThat(column("version")).isEqualTo(1L);
		}
		finally {
			release.countDown();
			threads.shutdownNow();
		}
	}

	private Callable<MvcTestResult> assignTo(User actor, User assignee) {
		return change(actor, HttpMethod.POST, "/assign", "{\"assigneeId\": " + assignee.getId() + "}");
	}

	private Callable<MvcTestResult> moveTo(User actor, String status) {
		return change(actor, HttpMethod.POST, "/status", "{\"status\": \"" + status + "\"}");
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
