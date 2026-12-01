package io.github.viveksadhu9725.helpdesk.user;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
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
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.viveksadhu9725.helpdesk.IntegrationTest;
import io.github.viveksadhu9725.helpdesk.auth.JwtService;
import io.github.viveksadhu9725.helpdesk.common.error.ConflictException;
import io.github.viveksadhu9725.helpdesk.user.dto.UpdateUserRequest;

/**
 * The "at least one active admin" rule against the real database, including two admins who
 * demote each other at the same moment.
 *
 * <p>The rule depends on how many active admins exist in the whole table, so every test first
 * disables all admins left behind by other tests and then creates exactly the two it needs.
 */
@IntegrationTest
class LastAdminTest {

	private static final UpdateUserRequest DEMOTE = new UpdateUserRequest(null, Role.AGENT, null);

	@Autowired
	private UserService userService;

	@Autowired
	private UserRepository users;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private TransactionTemplate transactions;

	@Autowired
	private MockMvcTester mvc;

	@Autowired
	private JwtService jwtService;

	private User first;

	private User second;

	/**
	 * Disables every admin left by other tests. Integration tests share one database and run one
	 * class at a time; tests that need an admin create their own, so none relies on these.
	 */
	@BeforeEach
	void exactlyTwoActiveAdmins() {
		jdbc.update("update users set active = false where role = 'ADMIN' and active");
		first = newAdmin();
		second = newAdmin();
	}

	@Test
	void anAdminDemotedAMomentAgoCannotDemoteTheLastActiveAdmin() {
		// The first admin's access token still says ADMIN after the demotion, for up to 15 minutes.
		String staleToken = "Bearer " + jwtService.issueAccessToken(first).value();
		userService.update(second.getId(), first.getId(), DEMOTE);

		var result = mvc.patch()
			.uri("/api/v1/users/{id}", second.getId())
			.header(HttpHeaders.AUTHORIZATION, staleToken)
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"active\": false}")
			.exchange();

		assertThat(result).hasStatus(HttpStatus.CONFLICT).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(result).bodyJson().extractingPath("$.detail").isEqualTo(UserService.LAST_ADMIN);
		assertThat(activeAdmins()).containsExactly(second.getId());
	}

	/**
	 * The first demotion is held open (locks taken, not committed) until the second one is either
	 * waiting for a lock or finished. With the admin rows locked, the second one waits, then counts
	 * the admins after the first commit and is refused. Without the lock, both read "two admins",
	 * both succeed, and no active admin is left: this test then fails.
	 */
	@Test
	void twoAdminsDemotingEachOtherAtTheSameMomentLeaveOneAdmin() throws Exception {
		CountDownLatch firstApplied = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		ExecutorService threads = Executors.newFixedThreadPool(2);
		try {
			Future<Boolean> firstDemotes = threads.submit(() -> {
				try {
					transactions.executeWithoutResult(status -> {
						userService.update(first.getId(), second.getId(), DEMOTE);
						firstApplied.countDown();
						await(release);
					});
					return true;
				}
				catch (ConflictException ex) {
					return false;
				}
			});
			assertThat(firstApplied.await(30, TimeUnit.SECONDS)).isTrue();
			Future<Boolean> secondDemotes = threads.submit(demotion(second, first));
			waitUntilDoneOrWaitingForALock(secondDemotes);
			release.countDown();

			assertThat(firstDemotes.get(30, TimeUnit.SECONDS)).isTrue();
			assertThat(secondDemotes.get(30, TimeUnit.SECONDS)).isFalse();
		}
		finally {
			release.countDown();
			threads.shutdownNow();
		}
		assertThat(activeAdmins()).containsExactly(first.getId());
	}

	/** The same race without any orchestration, started together; repeated because timing varies. */
	@RepeatedTest(5)
	void parallelMutualDemotionsNeverRemoveEveryAdmin() throws Exception {
		CountDownLatch start = new CountDownLatch(1);
		List<Boolean> outcomes = new ArrayList<>();
		ExecutorService threads = Executors.newFixedThreadPool(2);
		try {
			Future<Boolean> a = threads.submit(startingAt(start, demotion(first, second)));
			Future<Boolean> b = threads.submit(startingAt(start, demotion(second, first)));
			start.countDown();
			outcomes.add(a.get(30, TimeUnit.SECONDS));
			outcomes.add(b.get(30, TimeUnit.SECONDS));
		}
		finally {
			threads.shutdownNow();
		}

		assertThat(outcomes).containsExactlyInAnyOrder(true, false);
		assertThat(activeAdmins()).hasSize(1);
	}

	private Callable<Boolean> demotion(User actor, User target) {
		return () -> {
			try {
				userService.update(actor.getId(), target.getId(), DEMOTE);
				return true;
			}
			catch (ConflictException ex) {
				return false;
			}
		};
	}

	private static Callable<Boolean> startingAt(CountDownLatch start, Callable<Boolean> task) {
		return () -> {
			start.await();
			return task.call();
		};
	}

	private User newAdmin() {
		return users.save(new User("admin-" + UUID.randomUUID() + "@example.com", "hash", "Admin", Role.ADMIN));
	}

	private List<Long> activeAdmins() {
		return jdbc.queryForList("select id from users where role = 'ADMIN' and active order by id", Long.class);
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
		throw new AssertionError("The second demotion neither finished nor waited for a lock");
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
