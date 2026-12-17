package io.github.viveksadhu9725.helpdesk.ai;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;

import tools.jackson.databind.json.JsonMapper;

/**
 * The shared secret must not end up in the log. It is the AI service's only authentication, and a
 * log is copied, pasted into an issue and shipped to whatever collects logs in production; a secret
 * that reaches it has to be treated as published and changed everywhere.
 *
 * <p>So this listens to everything the backend's own code logs, down to debug level, while the
 * client is driven through every way a call can go wrong - including the one about the token
 * itself, which is the tempting place to print it "to help with debugging" - and then reads back
 * what was written. Stack traces are rendered in full, because a value that reached an exception
 * message would otherwise slip past a check that only reads the log line.
 *
 * <p>It listens to this project's own logger rather than to the root one. That is the claim worth
 * making - the backend does not write the secret anywhere - and the root logger would add the stub
 * service's and Jetty's debug output, which is test scaffolding that does not exist in production
 * and which, at debug level, is voluminous enough to change the timing of the calls being tested.
 */
class AiClientSecretTest {

	private static final String TOKEN = "s3cr3t-value-that-must-never-be-logged";

	private WireMockServer aiService;

	private AiClient client;

	private Logger backendLogger;

	private Level previousLevel;

	private ListAppender<ILoggingEvent> everythingLogged;

	@BeforeEach
	void listenToEverything() {
		this.aiService = new WireMockServer(WireMockConfiguration.options().dynamicPort());
		this.aiService.start();
		AiProperties properties = new AiProperties(true, this.aiService.baseUrl(), TOKEN,
				new AiProperties.RateLimit(20, Duration.ofMinutes(1)));
		this.backendLogger = (Logger) LoggerFactory.getLogger("io.github.viveksadhu9725.helpdesk");
		this.previousLevel = this.backendLogger.getLevel();
		this.backendLogger.setLevel(Level.DEBUG);
		this.everythingLogged = new ListAppender<>();
		this.everythingLogged.start();
		this.backendLogger.addAppender(this.everythingLogged);
		// Built inside the window on purpose: the constructor logs too, and it is the one place
		// holding the token when it builds the client.
		this.client = new AiClient(properties, JsonMapper.builder().build(), Duration.ofSeconds(2),
				Duration.ofSeconds(2), Duration.ofSeconds(2));
	}

	@AfterEach
	void stopListening() {
		this.backendLogger.detachAppender(this.everythingLogged);
		this.everythingLogged.stop();
		this.backendLogger.setLevel(this.previousLevel);
		this.client.close();
		this.aiService.stop();
	}

	@Test
	void writesTheSecretNowhereWhateverTheServiceDoes() {
		callAndIgnoreTheFailure(401);
		callAndIgnoreTheFailure(403);
		callAndIgnoreTheFailure(500);
		callAndIgnoreTheFailure(404);
		stub(aResponse().withStatus(200).withHeader("Content-Type", "application/json").withBody("{\"provider\": "));
		catchThrowable(this.client::meta);
		stub(aResponse().withStatus(200)
			.withHeader("Content-Type", "application/json")
			.withBody("{\"provider\":\"fake\",\"models\":{\"chat\":\"c\",\"embedding\":\"e\"},"
					+ "\"embeddingDimensions\":768,\"promptVersions\":{}}"));
		this.client.meta();

		assertThat(everythingWritten()).isNotEmpty().allSatisfy(line -> assertThat(line).doesNotContain(TOKEN));
	}

	@Test
	void saysWhatToCheckWhenTheServiceRefusesTheTokenWithoutPrintingEitherHalfOfIt() {
		callAndIgnoreTheFailure(401);

		assertThat(everythingWritten()).anySatisfy(line -> assertThat(line).contains("AI_INTERNAL_TOKEN")
			.contains("INTERNAL_TOKEN")
			.doesNotContain(TOKEN));
	}

	private void callAndIgnoreTheFailure(int status) {
		stub(aResponse().withStatus(status)
			.withHeader("Content-Type", "application/json")
			.withBody("{\"code\":\"UNAUTHORIZED\",\"detail\":\"the internal token is missing or wrong\"}"));
		catchThrowable(this.client::meta);
	}

	private void stub(com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder response) {
		this.aiService.resetAll();
		this.aiService.stubFor(get(urlEqualTo("/v1/meta")).willReturn(response));
	}

	/** Every log line, with its stack trace rendered in full behind it. */
	private List<String> everythingWritten() {
		return this.everythingLogged.list.stream()
			.map(event -> event.getFormattedMessage()
					+ (event.getThrowableProxy() == null ? "" : ThrowableProxyUtil.asString(event.getThrowableProxy())))
			.toList();
	}

}
