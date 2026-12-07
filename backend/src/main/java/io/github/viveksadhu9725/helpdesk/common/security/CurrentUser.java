package io.github.viveksadhu9725.helpdesk.common.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.oauth2.jwt.Jwt;

import io.github.viveksadhu9725.helpdesk.common.error.UnauthorizedException;

/** Reads the signed-in user's id from their access token. */
public final class CurrentUser {

	public static final String SESSION_INVALID = "Your session is no longer valid. Please sign in again.";

	private static final Logger log = LoggerFactory.getLogger(CurrentUser.class);

	private CurrentUser() {
	}

	/**
	 * The token's {@code sub} claim, which this server always sets to the numeric user id.
	 *
	 * @throws UnauthorizedException if the subject is not a number. Only this server signs tokens,
	 * so that would point to a bug or a leaked signing key, which is why it is logged as a warning.
	 */
	public static long id(Jwt jwt) {
		try {
			return Long.parseLong(jwt.getSubject());
		}
		catch (NumberFormatException ex) {
			log.warn("Rejected a validly signed token whose subject is not a user id");
			throw new UnauthorizedException(SESSION_INVALID);
		}
	}

}
