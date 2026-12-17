package io.github.viveksadhu9725.helpdesk.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ConfigurableApplicationContext;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

import io.github.viveksadhu9725.helpdesk.ai.dto.AiMeta;

/** The one line at startup that says which provider the AI service on the other end is running. */
class AiServiceAnnouncerTest {

	private AiClient client;

	private AiServiceAnnouncer announcer;

	private Logger logger;

	private ListAppender<ILoggingEvent> written;

	@BeforeEach
	void setUp() {
		this.client = mock(AiClient.class);
		this.announcer = new AiServiceAnnouncer(this.client);
		this.logger = (Logger) LoggerFactory.getLogger(AiServiceAnnouncer.class);
		this.logger.setLevel(Level.INFO);
		this.written = new ListAppender<>();
		this.written.start();
		this.logger.addAppender(this.written);
	}

	@AfterEach
	void tearDown() {
		this.logger.detachAppender(this.written);
		this.written.stop();
		this.logger.setLevel(null);
	}

	@Test
	void saysWhichProviderAndModelAnsweredAndHowManyNumbersAnEmbeddingHas() {
		given(this.client.isEnabled()).willReturn(true);
		given(this.client.meta()).willReturn(new AiMeta("gemini",
				new AiMeta.Models("gemini-3.5-flash-lite", "text-embedding-004"), 768,
				Map.of("classify", "classify_v1")));

		this.announcer.announce();

		assertThat(messages()).anySatisfy(line -> assertThat(line).contains("gemini")
			.contains("gemini-3.5-flash-lite")
			.contains("768")
			.contains("classify_v1"));
	}

	@Test
	void warnsLoudlyWhenTheServiceIsAnsweringFromAScript() {
		given(this.client.isEnabled()).willReturn(true);
		given(this.client.meta())
			.willReturn(new AiMeta("fake", new AiMeta.Models("scripted", "hashed"), 768, Map.of()));

		this.announcer.announce();

		assertThat(this.written.list).anySatisfy(event -> {
			assertThat(event.getLevel()).isEqualTo(Level.WARN);
			assertThat(event.getFormattedMessage()).contains("made up").contains("LLM_PROVIDER");
		});
	}

	@Test
	void saysThereAreNoPromptsYetRatherThanPrintingAnEmptyObject() {
		given(this.client.isEnabled()).willReturn(true);
		given(this.client.meta())
			.willReturn(new AiMeta("ollama", new AiMeta.Models("llama3.2", "nomic-embed-text"), 768, Map.of()));

		this.announcer.announce();

		assertThat(messages()).anySatisfy(line -> assertThat(line).contains("none yet"));
	}

	@Test
	void doesNotStopTheBackendStartingWhenTheServiceIsDown() {
		given(this.client.isEnabled()).willReturn(true);
		given(this.client.meta()).willThrow(new AiUnavailableException(AiUnavailableException.UNREACHABLE));

		this.announcer.announce();

		assertThat(messages()).anySatisfy(line -> assertThat(line).contains("started anyway").contains("503"));
	}

	@Test
	void survivesAnythingElseTheCallCouldThrow() {
		given(this.client.isEnabled()).willReturn(true);
		given(this.client.meta()).willThrow(new IllegalStateException("something nobody thought of"));

		this.announcer.announce();

		assertThat(messages()).anySatisfy(line -> assertThat(line).contains("started anyway"));
	}

	@Test
	void asksNothingWhenTheAiIsSwitchedOff() {
		given(this.client.isEnabled()).willReturn(false);

		this.announcer.onApplicationEvent(readyEvent());

		then(this.client).should(never()).meta();
	}

	private List<String> messages() {
		return this.written.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
	}

	private static ApplicationReadyEvent readyEvent() {
		return new ApplicationReadyEvent(new SpringApplication(), new String[0],
				mock(ConfigurableApplicationContext.class), null);
	}

}
