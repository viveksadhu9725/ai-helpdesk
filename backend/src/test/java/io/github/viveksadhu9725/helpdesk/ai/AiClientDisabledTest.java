package io.github.viveksadhu9725.helpdesk.ai;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.time.Duration;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;

import tools.jackson.databind.json.JsonMapper;

/**
 * What the client does with {@code AI_ENABLED=false}.
 *
 * <p>The stub service here is given a working address and a working stub, and the client is pointed
 * straight at it - and still must not touch it. That is the only way to show that "no call is
 * attempted" is a property of the switch rather than of there being nowhere to call.
 */
class AiClientDisabledTest {

	private WireMockServer aiService;

	private AiClient client;

	@BeforeEach
	void startAServiceThatMustNotBeCalled() {
		this.aiService = new WireMockServer(WireMockConfiguration.options().dynamicPort());
		this.aiService.start();
		this.aiService.stubFor(get(urlEqualTo("/v1/meta")).willReturn(aResponse().withStatus(200)
			.withHeader("Content-Type", "application/json")
			.withBody("{\"provider\":\"fake\",\"models\":{\"chat\":\"c\",\"embedding\":\"e\"},"
					+ "\"embeddingDimensions\":768,\"promptVersions\":{}}")));
		AiProperties off = new AiProperties(false, this.aiService.baseUrl(), "a-secret",
				new AiProperties.RateLimit(20, Duration.ofMinutes(1)));
		this.client = new AiClient(off, JsonMapper.builder().build());
	}

	@AfterEach
	void stopEverything() {
		this.client.close();
		this.aiService.stop();
	}

	@Test
	void saysThatItIsOff() {
		assertThat(this.client.isEnabled()).isFalse();
	}

	@Test
	void makesNoHttpCallAtAll() {
		assertThatExceptionOfType(AiDisabledException.class).isThrownBy(this.client::meta);

		assertThat(this.aiService.getAllServeEvents()).isEmpty();
	}

	@Test
	void failsLoudlyRatherThanReturningSomethingAFeatureWouldBelieve() {
		// Not an AiUnavailableException: that means "the service is away, try later", which would
		// hide a mistake in the backend's own code behind a message inviting the user to retry.
		assertThatExceptionOfType(AiDisabledException.class).isThrownBy(this.client::meta)
			.withMessageContaining("AI_ENABLED is false")
			.withMessageContaining("isEnabled")
			.withMessageContaining("/v1/meta");
		assertThat(new AiDisabledException("/v1/meta")).isNotInstanceOf(AiUnavailableException.class)
			.isInstanceOf(IllegalStateException.class);
	}

	@Test
	void hasNoAddressToOffer() {
		AiProperties off = new AiProperties(false, null, null, new AiProperties.RateLimit(20, Duration.ofMinutes(1)));

		assertThatExceptionOfType(IllegalStateException.class).isThrownBy(off::serviceUri)
			.withMessageContaining("AI_ENABLED");
	}

}
