package io.github.viveksadhu9725.helpdesk.auth;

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
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.viveksadhu9725.helpdesk.IntegrationTest;
import io.github.viveksadhu9725.helpdesk.common.error.UnauthorizedException;
import io.github.viveksadhu9725.helpdesk.user.Role;
import io.github.viveksadhu9725.helpdesk.user.User;
import io.github.viveksadhu9725.helpdesk.user.UserRepository;

/** Refreshes that run at the same moment, against the real database and its row locks. */
@IntegrationTest
class RefreshTokenConcurrencyTest {

	@Autowired
	private RefreshTokenService refreshTokens;

	@Autowired
	private UserRepository users;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private TransactionTemplate transactions;

	/**
	 * Two browser tabs refreshing the same token. The row lock makes the second refresh wait for
	 * the first, so exactly one of them rotates the token; the other lands inside the grace window
	 * and is refused without ending the session. Repeated because the two calls may not overlap on
	 * every run; each run uses a fresh session.
	 */
	@RepeatedTest(5)
	void twoParallelRefreshesOfOneTokenRotateItExactlyOnce() throws Exception {
		String token = refreshTokens.issue(newUser()).value();
		CountDownLatch start = new CountDownLatch(1);
		Callable<Boolean> refresh = () -> {
			start.await();
			try {
				refreshTokens.rotate(token);
				return true;
			}
			catch (UnauthorizedException ex) {
				return false;
			}
		};

		List<Boolean> outcomes = new ArrayList<>();
		ExecutorService threads = Executors.newFixedThreadPool(2);
		try {
			Future<Boolean> first = threads.submit(refresh);
			Future<Boolean> second = threads.submit(refresh);
			start.countDown();
			outcomes.add(first.get(30, TimeUnit.SECONDS));
			outcomes.add(second.get(30, TimeUnit.SECONDS));
		}
		finally {
			threads.shutdownNow();
		}

		assertThat(outcomes).containsExactlyInAnyOrder(true, false);
		String family = jdbc.queryForObject("select family_id::text from refresh_tokens where token_hash = ?",
				String.class, RefreshTokenService.hash(token));
		assertThat(jdbc.queryForList("select revoke_reason from refresh_tokens where family_id = ?::uuid order by id",
				String.class, family))
			.as("the first token is rotated, the one new token is still active, nothing was revoked as reuse")
			.containsExactly("ROTATED", null);
	}

	/**
	 * A stolen old token is replayed while the real user's refresh is still running. That refresh
	 * creates a new token that the reuse detection could easily miss: it is not committed yet when
	 * the revocation starts. Here the user's refresh is held open on purpose until the replay is
	 * waiting for its lock, so the order is the same on every run.
	 */
	@Test
	void reuseDetectedWhileARotationIsInFlightAlsoRevokesTheNewToken() throws Exception {
		String first = refreshTokens.issue(newUser()).value();
		String second = refreshTokens.rotate(first).token().value();
		// The first token was rotated longer ago than the grace window.
		jdbc.update("update refresh_tokens set revoked_at = revoked_at - interval '11 seconds' where token_hash = ?",
				RefreshTokenService.hash(first));
		CountDownLatch rotated = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		AtomicReference<String> third = new AtomicReference<>();

		ExecutorService threads = Executors.newFixedThreadPool(2);
		try {
			// The real user: rotates the second token, then keeps the transaction open.
			Future<?> user = threads.submit(() -> transactions.executeWithoutResult(status -> {
				third.set(refreshTokens.rotate(second).token().value());
				rotated.countDown();
				await(release);
			}));
			assertThat(rotated.await(30, TimeUnit.SECONDS)).isTrue();
			// The thief: replays the first token, which must wait for the user's lock.
			Future<Boolean> thief = threads.submit(() -> {
				try {
					refreshTokens.rotate(first);
					return true;
				}
				catch (UnauthorizedException ex) {
					return false;
				}
			});
			waitUntilASessionWaitsForALock();
			release.countDown();
			user.get(30, TimeUnit.SECONDS);

			assertThat(thief.get(30, TimeUnit.SECONDS)).isFalse();
		}
		finally {
			release.countDown();
			threads.shutdownNow();
		}
		assertThat(revokeReason(third.get())).as("the token the user's refresh created").isEqualTo("REUSE_DETECTED");
		assertThat(revokeReason(second)).isEqualTo("ROTATED");
	}

	private User newUser() {
		return users.save(new User("user-" + UUID.randomUUID() + "@example.com", "hash", "Asha Rao", Role.CUSTOMER));
	}

	private String revokeReason(String token) {
		return jdbc.queryForObject("select revoke_reason from refresh_tokens where token_hash = ?", String.class,
				RefreshTokenService.hash(token));
	}

	private void waitUntilASessionWaitsForALock() throws InterruptedException {
		for (int i = 0; i < 200; i++) {
			Integer waiting = jdbc.queryForObject("select count(*) from pg_stat_activity "
					+ "where wait_event_type = 'Lock' and datname = current_database()", Integer.class);
			if (waiting != null && waiting > 0) {
				return;
			}
			Thread.sleep(50);
		}
		throw new AssertionError("The replayed token never waited for the user's lock");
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
