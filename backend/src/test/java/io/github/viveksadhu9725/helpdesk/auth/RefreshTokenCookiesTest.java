package io.github.viveksadhu9725.helpdesk.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseCookie;

import io.github.viveksadhu9725.helpdesk.MutableClock;
import io.github.viveksadhu9725.helpdesk.auth.RefreshTokenService.IssuedRefreshToken;

class RefreshTokenCookiesTest {

	private static final Instant NOW = Instant.parse("2026-03-01T10:00:00Z");

	private final MutableClock clock = new MutableClock(NOW);

	@Test
	void cookieIsLockedDown() {
		ResponseCookie cookie = cookies(true).create(new IssuedRefreshToken("raw-value", NOW.plus(Duration.ofDays(7))));

		assertThat(cookie.getName()).isEqualTo("helpdesk_refresh");
		assertThat(cookie.getValue()).isEqualTo("raw-value");
		assertThat(cookie.isHttpOnly()).isTrue();
		assertThat(cookie.getSameSite()).isEqualTo("Strict");
		assertThat(cookie.getPath()).isEqualTo("/api/v1/auth");
		assertThat(cookie.isSecure()).isTrue();
		assertThat(cookie.getMaxAge()).isEqualTo(Duration.ofDays(7));
		assertThat(cookie.getDomain()).isNull();
	}

	@Test
	void maxAgeIsTheRemainingLifetimeOfTheToken() {
		clock.advance(Duration.ofHours(1));

		ResponseCookie cookie = cookies(true).create(new IssuedRefreshToken("raw-value", NOW.plus(Duration.ofDays(7))));

		assertThat(cookie.getMaxAge()).isEqualTo(Duration.ofDays(7).minusHours(1));
	}

	@Test
	void secureFlagCanBeTurnedOffForPlainHttpDevelopment() {
		ResponseCookie cookie = cookies(false).create(new IssuedRefreshToken("raw-value", NOW.plus(Duration.ofDays(7))));

		assertThat(cookie.isSecure()).isFalse();
	}

	@Test
	void headerValueHasEveryAttribute() {
		String header = cookies(true).create(new IssuedRefreshToken("raw-value", NOW.plus(Duration.ofSeconds(90))))
			.toString();

		assertThat(header).startsWith("helpdesk_refresh=raw-value")
			.contains("; Path=/api/v1/auth", "; Max-Age=90", "; Secure", "; HttpOnly", "; SameSite=Strict");
	}

	@Test
	void clearingCookieHasTheSameAttributesAndMaxAgeZero() {
		ResponseCookie cleared = cookies(true).clear();

		assertThat(cleared.getName()).isEqualTo("helpdesk_refresh");
		assertThat(cleared.getValue()).isEmpty();
		assertThat(cleared.getMaxAge()).isZero();
		assertThat(cleared.isHttpOnly()).isTrue();
		assertThat(cleared.getSameSite()).isEqualTo("Strict");
		assertThat(cleared.getPath()).isEqualTo("/api/v1/auth");
		assertThat(cleared.isSecure()).isTrue();
	}

	@Test
	void clearingCookieFollowsTheSecureSetting() {
		assertThat(cookies(false).clear().isSecure()).isFalse();
	}

	private RefreshTokenCookies cookies(boolean secure) {
		return new RefreshTokenCookies(
				new RefreshTokenProperties(Duration.ofDays(7), Duration.ofSeconds(10), secure, "-"), clock);
	}

}
