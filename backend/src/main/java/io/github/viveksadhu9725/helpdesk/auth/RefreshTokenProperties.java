package io.github.viveksadhu9725.helpdesk.auth;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings for refresh tokens, bound from {@code helpdesk.refresh-token.*}. Checked when they are
 * bound, so bad values stop the application at startup.
 *
 * @param ttl how long a refresh token lives ({@code JWT_REFRESH_TTL}, default 7 days). Every
 * refresh issues a new token with a full lifetime, so this is how long a user can stay away
 * and still be signed in
 * @param reuseGracePeriod how long after a rotation the old token is answered with a plain 401
 * instead of being treated as stolen (see {@link RefreshTokenService#rotate})
 * @param cookieSecure whether the cookie carries {@code Secure} (sent over HTTPS only). Only the
 * dev and test profiles turn it off, for plain {@code http://localhost}
 * @param cleanupCron when expired tokens are deleted; {@code "-"} turns the job off
 */
@ConfigurationProperties("helpdesk.refresh-token")
public record RefreshTokenProperties(Duration ttl, Duration reuseGracePeriod, boolean cookieSecure,
		String cleanupCron) {

	public RefreshTokenProperties {
		if (ttl == null || ttl.isNegative() || ttl.isZero()) {
			throw new IllegalArgumentException("JWT_REFRESH_TTL must be a positive duration, for example 7d.");
		}
		if (reuseGracePeriod == null || reuseGracePeriod.isNegative() || reuseGracePeriod.compareTo(ttl) >= 0) {
			throw new IllegalArgumentException(
					"helpdesk.refresh-token.reuse-grace-period must be zero or positive and shorter than the token lifetime.");
		}
	}

}
