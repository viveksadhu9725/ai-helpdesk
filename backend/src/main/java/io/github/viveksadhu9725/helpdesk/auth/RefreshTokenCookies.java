package io.github.viveksadhu9725.helpdesk.auth;

import java.time.Clock;
import java.time.Duration;

import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

import io.github.viveksadhu9725.helpdesk.auth.RefreshTokenService.IssuedRefreshToken;

/**
 * Builds the refresh-token cookie. Every place that sets or clears it goes through here, so the
 * attributes can't drift apart (a clearing cookie with another path, for example, would not
 * remove the original).
 *
 * <ul>
 * <li>{@code HttpOnly}: page scripts can't read it, so an XSS bug can't steal it;</li>
 * <li>{@code SameSite=Strict}: the browser never sends it with a request started by another site;</li>
 * <li>{@code Path=/api/v1/auth}: it travels only to the auth endpoints, not with every API call;</li>
 * <li>{@code Secure}: HTTPS only, unless turned off for local http development;</li>
 * <li>{@code Max-Age}: the token's remaining lifetime, so the browser drops it when the server would
 * refuse it anyway.</li>
 * </ul>
 */
@Component
public class RefreshTokenCookies {

	public static final String NAME = "helpdesk_refresh";

	public static final String PATH = "/api/v1/auth";

	private final boolean secure;

	private final Clock clock;

	public RefreshTokenCookies(RefreshTokenProperties properties, Clock clock) {
		this.secure = properties.cookieSecure();
		this.clock = clock;
	}

	/** A cookie that carries the token until it expires. */
	public ResponseCookie create(IssuedRefreshToken token) {
		Duration remaining = Duration.between(clock.instant(), token.expiresAt());
		return base(token.value()).maxAge(remaining.isNegative() ? Duration.ZERO : remaining).build();
	}

	/** A cookie that makes the browser delete the token: same name and attributes, {@code Max-Age=0}. */
	public ResponseCookie clear() {
		return base("").maxAge(Duration.ZERO).build();
	}

	private ResponseCookie.ResponseCookieBuilder base(String value) {
		return ResponseCookie.from(NAME, value).httpOnly(true).secure(secure).sameSite("Strict").path(PATH);
	}

}
