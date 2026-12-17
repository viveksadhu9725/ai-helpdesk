package io.github.viveksadhu9725.helpdesk.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AiPropertiesTest {

	private static final AiProperties.RateLimit LIMIT = new AiProperties.RateLimit(20, Duration.ofMinutes(1));

	@Test
	void startsWithNeitherTheUrlNorTheTokenWhenAiIsOff() {
		assertThatCode(() -> new AiProperties(false, null, null, LIMIT)).doesNotThrowAnyException();
	}

	@Test
	void refusesAnEnabledClientWithNoServiceUrl() {
		assertThatIllegalArgumentException().isThrownBy(() -> new AiProperties(true, null, "secret", LIMIT))
			.withMessageContaining("AI_SERVICE_URL");
	}

	@Test
	void refusesAnEnabledClientWithNoToken() {
		assertThatIllegalArgumentException()
			.isThrownBy(() -> new AiProperties(true, "http://localhost:8000", null, LIMIT))
			.withMessageContaining("AI_INTERNAL_TOKEN");
	}

	@ParameterizedTest
	@ValueSource(strings = { "", "   " })
	void treatsAnEmptySettingAsMissing(String blank) {
		assertThatIllegalArgumentException().isThrownBy(() -> new AiProperties(true, blank, "secret", LIMIT))
			.withMessageContaining("AI_SERVICE_URL");
		assertThatIllegalArgumentException()
			.isThrownBy(() -> new AiProperties(true, "http://localhost:8000", blank, LIMIT))
			.withMessageContaining("AI_INTERNAL_TOKEN");
	}

	@ParameterizedTest
	@ValueSource(strings = { "localhost:8000", "ftp://localhost:8000", "/v1", "not a url" })
	void refusesAServiceUrlThatIsNotAnAbsoluteHttpAddress(String url) {
		assertThatIllegalArgumentException().isThrownBy(() -> new AiProperties(true, url, "secret", LIMIT))
			.withMessageContaining("AI_SERVICE_URL");
	}

	@Test
	void dropsATrailingSlashSoThatEveryPathIsJoinedTheSameWay() {
		AiProperties properties = new AiProperties(true, "http://localhost:8000/", "secret", LIMIT);

		assertThat(properties.serviceUrl()).isEqualTo("http://localhost:8000");
	}

	@Test
	void trimsSurroundingSpaceFromTheTokenBecauseAnEnvFileIsEditedByHand() {
		AiProperties properties = new AiProperties(true, "http://localhost:8000", "  secret  ", LIMIT);

		assertThat(properties.internalToken()).isEqualTo("secret");
	}

	@Test
	void neverPrintsTheToken() {
		AiProperties properties = new AiProperties(true, "http://localhost:8000", "super-secret", LIMIT);

		assertThat(properties.toString()).doesNotContain("super-secret").contains("http://localhost:8000");
	}

	@Test
	void refusesARateLimitThatWouldLetNothingThrough() {
		assertThatIllegalArgumentException()
			.isThrownBy(() -> new AiProperties(false, null, null, new AiProperties.RateLimit(0, Duration.ofMinutes(1))))
			.withMessageContaining("max-requests");
	}

	@Test
	void refusesARateLimitWindowThatIsNotPositive() {
		assertThatIllegalArgumentException()
			.isThrownBy(() -> new AiProperties(false, null, null, new AiProperties.RateLimit(20, Duration.ZERO)))
			.withMessageContaining("window");
	}

	@Test
	void refusesAMissingRateLimitBlockRatherThanInventingOne() {
		assertThatIllegalArgumentException().isThrownBy(() -> new AiProperties(false, null, null, null))
			.withMessageContaining("helpdesk.ai.rate-limit");
	}

}
