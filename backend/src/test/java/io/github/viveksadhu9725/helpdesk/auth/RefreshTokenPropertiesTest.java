package io.github.viveksadhu9725.helpdesk.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Duration;

import org.junit.jupiter.api.Test;

class RefreshTokenPropertiesTest {

	private static final Duration TTL = Duration.ofDays(7);

	private static final Duration GRACE = Duration.ofSeconds(10);

	@Test
	void acceptsValidSettings() {
		var properties = new RefreshTokenProperties(TTL, GRACE, true, "0 30 3 * * *");

		assertThat(properties.ttl()).isEqualTo(TTL);
		assertThat(properties.reuseGracePeriod()).isEqualTo(GRACE);
		assertThat(properties.cookieSecure()).isTrue();
	}

	@Test
	void ttlMustBePositive() {
		assertThatIllegalArgumentException().isThrownBy(() -> new RefreshTokenProperties(Duration.ZERO, GRACE, true, "-"))
			.withMessageContaining("JWT_REFRESH_TTL");
		assertThatIllegalArgumentException().isThrownBy(() -> new RefreshTokenProperties(null, GRACE, true, "-"))
			.withMessageContaining("JWT_REFRESH_TTL");
	}

	@Test
	void graceWindowMayBeZeroButNotNegative() {
		assertThat(new RefreshTokenProperties(TTL, Duration.ZERO, true, "-").reuseGracePeriod()).isZero();
		assertThatIllegalArgumentException()
			.isThrownBy(() -> new RefreshTokenProperties(TTL, Duration.ofSeconds(-1), true, "-"))
			.withMessageContaining("reuse-grace-period");
	}

	@Test
	void graceWindowMustBeShorterThanTheTokenLifetime() {
		assertThatIllegalArgumentException()
			.isThrownBy(() -> new RefreshTokenProperties(Duration.ofMinutes(1), Duration.ofMinutes(1), true, "-"))
			.withMessageContaining("reuse-grace-period");
	}

}
