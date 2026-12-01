package io.github.viveksadhu9725.helpdesk.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Deletes refresh tokens that expired more than a day ago, once a day by default
 * ({@code helpdesk.refresh-token.cleanup-cron}). Without it the table would grow by one row per
 * login and refresh forever.
 *
 * <p>With several instances each one runs the job; that is harmless, because the delete is the
 * same for all of them and the second run simply finds nothing left.
 */
@Component
public class RefreshTokenCleanupJob {

	private static final Logger log = LoggerFactory.getLogger(RefreshTokenCleanupJob.class);

	private final RefreshTokenService refreshTokens;

	public RefreshTokenCleanupJob(RefreshTokenService refreshTokens) {
		this.refreshTokens = refreshTokens;
	}

	@Scheduled(cron = "${helpdesk.refresh-token.cleanup-cron}", zone = "UTC")
	public void deleteExpiredTokens() {
		int deleted = refreshTokens.deleteExpired();
		log.info("Deleted {} expired refresh token(s)", deleted);
	}

}
