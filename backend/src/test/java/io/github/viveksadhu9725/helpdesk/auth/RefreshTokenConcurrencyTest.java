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

import org.junit.jupiter.api.RepeatedTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.viveksadhu9725.helpdesk.IntegrationTest;
import io.github.viveksadhu9725.helpdesk.common.error.UnauthorizedException;
import io.github.viveksadhu9725.helpdesk.user.Role;
import io.github.viveksadhu9725.helpdesk.user.User;
import io.github.viveksadhu9725.helpdesk.user.UserRepository;

/**
 * Two browser tabs refreshing the same token at the same moment, against the real database. The
 * row lock makes the second refresh wait for the first, so exactly one of them rotates the token;
 * the other lands inside the grace window and is refused without ending the session.
 */
@IntegrationTest
class RefreshTokenConcurrencyTest {

	@Autowired
	private RefreshTokenService refreshTokens;

	@Autowired
	private UserRepository users;

	@Autowired
	private JdbcTemplate jdbc;

	// Repeated because a race may not happen on every run; each run uses a fresh session.
	@RepeatedTest(5)
	void twoParallelRefreshesOfOneTokenRotateItExactlyOnce() throws Exception {
		User user = users.save(new User("user-" + UUID.randomUUID() + "@example.com", "hash", "Asha Rao",
				Role.CUSTOMER));
		String token = refreshTokens.issue(user).value();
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

}
