package io.github.viveksadhu9725.helpdesk.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import io.github.viveksadhu9725.helpdesk.IntegrationTest;

/**
 * The AI package inside the real application context, which is the only place that can show the
 * beans are actually there and bound - a unit test builds them by hand and so would pass with the
 * properties never scanned at all.
 *
 * <p>The test profile leaves the AI switched off, which is also the default everywhere else, so
 * this doubles as the proof that the whole application starts with neither an address nor a token
 * for a service it is not going to call.
 */
@IntegrationTest
class AiWiringTest {

	@Autowired
	private AiProperties properties;

	@Autowired
	private AiClient client;

	@Autowired
	private AiRateLimiter rateLimiter;

	@Test
	void startsTheWholeApplicationWithTheAiSwitchedOffAndNeitherSettingSet() {
		assertThat(this.properties.enabled()).isFalse();
		assertThat(this.properties.serviceUrl()).isNullOrEmpty();
		assertThat(this.properties.internalToken()).isNullOrEmpty();
		assertThat(this.client.isEnabled()).isFalse();
	}

	@Test
	void refusesToCallAServiceItWasNotGiven() {
		assertThatExceptionOfType(AiDisabledException.class).isThrownBy(this.client::meta);
	}

	@Test
	void bindsTheRateLimitFromTheSettingsAndCountsWithIt() {
		assertThat(this.properties.rateLimit().maxRequests()).isEqualTo(20);
		assertThat(this.properties.rateLimit().window()).isEqualTo(Duration.ofMinutes(1));
		assertThat(this.rateLimiter.tryAcquire(1L).allowed()).isTrue();
	}

}
