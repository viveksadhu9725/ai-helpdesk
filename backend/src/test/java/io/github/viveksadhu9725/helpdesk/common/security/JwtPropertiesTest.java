package io.github.viveksadhu9725.helpdesk.common.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class JwtPropertiesTest {

	static final String TEST_SECRET = base64("helpdesk-test-only-signing-key-0123456789-never-use-outside-tests");

	private static final Duration TTL = Duration.ofMinutes(15);

	@Test
	void acceptsABase64SecretOfAtLeast256Bits() {
		var properties = new JwtProperties(base64("x".repeat(32)), TTL);

		assertThat(properties.signingKey().getEncoded()).hasSize(32);
		assertThat(properties.signingKey().getAlgorithm()).isEqualTo("HmacSHA256");
		assertThat(properties.accessTtl()).isEqualTo(TTL);
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = { "   " })
	void rejectsAMissingSecret(String secret) {
		assertThatIllegalArgumentException().isThrownBy(() -> new JwtProperties(secret, TTL))
			.withMessageContaining("JWT_SECRET is not set");
	}

	@Test
	void rejectsASecretThatIsNotBase64() {
		assertThatIllegalArgumentException()
			.isThrownBy(() -> new JwtProperties("change-me-generate-with-openssl-rand-base64-64", TTL))
			.withMessageContaining("JWT_SECRET is not valid base64")
			.withMessageNotContaining("change-me");
	}

	@Test
	void rejectsASecretShorterThan256Bits() {
		assertThatIllegalArgumentException().isThrownBy(() -> new JwtProperties(base64("x".repeat(31)), TTL))
			.withMessageContaining("at least 32 bytes");
	}

	@Test
	void rejectsAMissingOrNonPositiveAccessTtl() {
		assertThatIllegalArgumentException().isThrownBy(() -> new JwtProperties(TEST_SECRET, null))
			.withMessageContaining("JWT_ACCESS_TTL");
		assertThatIllegalArgumentException().isThrownBy(() -> new JwtProperties(TEST_SECRET, Duration.ZERO))
			.withMessageContaining("JWT_ACCESS_TTL");
	}

	@Test
	void toStringHidesTheSecret() {
		var properties = new JwtProperties(TEST_SECRET, TTL);

		assertThat(properties.toString()).doesNotContain(TEST_SECRET).contains("PT15M");
	}

	static String base64(String raw) {
		return Base64.getEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
	}

}
