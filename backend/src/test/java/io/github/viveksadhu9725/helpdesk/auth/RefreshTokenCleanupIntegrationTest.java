package io.github.viveksadhu9725.helpdesk.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.viveksadhu9725.helpdesk.IntegrationTest;
import io.github.viveksadhu9725.helpdesk.user.Role;
import io.github.viveksadhu9725.helpdesk.user.User;
import io.github.viveksadhu9725.helpdesk.user.UserRepository;

/** The cleanup job against the real database, outside any test transaction, as the scheduler runs it. */
@IntegrationTest
class RefreshTokenCleanupIntegrationTest {

	@Autowired
	private RefreshTokenCleanupJob job;

	@Autowired
	private RefreshTokenService refreshTokens;

	@Autowired
	private UserRepository users;

	@Autowired
	private JdbcTemplate jdbc;

	@Test
	void deletesOnlyTokensThatExpiredMoreThanADayAgo() {
		User user = users.save(new User("user-" + UUID.randomUUID() + "@example.com", "hash", "Asha Rao",
				Role.CUSTOMER));
		String longExpired = refreshTokens.issue(user).value();
		String recentlyExpired = refreshTokens.issue(user).value();
		String valid = refreshTokens.issue(user).value();
		expire(longExpired, "2 days");
		expire(recentlyExpired, "1 hour");

		job.deleteExpiredTokens();

		assertThat(exists(longExpired)).isFalse();
		assertThat(exists(recentlyExpired)).isTrue();
		assertThat(exists(valid)).isTrue();
	}

	private void expire(String token, String ago) {
		jdbc.update("update refresh_tokens set expires_at = now() - ?::interval where token_hash = ?", ago,
				RefreshTokenService.hash(token));
	}

	private boolean exists(String token) {
		return jdbc.queryForObject("select count(*) from refresh_tokens where token_hash = ?", Integer.class,
				RefreshTokenService.hash(token)) == 1;
	}

}
