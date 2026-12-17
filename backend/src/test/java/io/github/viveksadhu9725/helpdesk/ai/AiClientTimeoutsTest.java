package io.github.viveksadhu9725.helpdesk.ai;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.Test;

/**
 * The two waits themselves. {@link AiClientTest} shortens them so that a timeout can be seen in a
 * second rather than in half a minute; this is where the real numbers are checked, because the
 * relationship between them is the whole point and it is easy to break by a well-meaning edit.
 */
class AiClientTimeoutsTest {

	/** What the AI service gives a generation before it gives up and answers 503 itself. */
	private static final Duration AI_SERVICE_GENERATION_DEADLINE = Duration.ofSeconds(20);

	@Test
	void waitsLongerForAnAnswerThanTheAiServiceWaitsForTheModel() {
		// If this were the other way round the backend would cut the socket while the AI service was
		// still working: no row in ai.llm_calls would say which model stalled, the backend would see
		// only a dead socket, and the service would carry on talking to the model for an answer
		// nobody is waiting for.
		assertThat(AiClient.READ_TIMEOUT).isGreaterThan(AI_SERVICE_GENERATION_DEADLINE);
	}

	@Test
	void leavesTheAiServiceEnoughHeadroomToNoticeRecordAndAnswer() {
		assertThat(AiClient.READ_TIMEOUT.minus(AI_SERVICE_GENERATION_DEADLINE))
			.isGreaterThanOrEqualTo(Duration.ofSeconds(5));
	}

	@Test
	void givesUpOnAnAddressNothingAnswersAtLongBeforeItGivesUpOnASlowAnswer() {
		// An address nothing is listening on is a mistake in the configuration or a service that is
		// down. Neither gets better by waiting the full read timeout for it.
		assertThat(AiClient.CONNECT_TIMEOUT).isLessThan(AiClient.READ_TIMEOUT);
	}

	@Test
	void holdsNoRequestForLongerThanHalfAMinute() {
		assertThat(AiClient.READ_TIMEOUT).isEqualTo(Duration.ofSeconds(25));
		assertThat(AiClient.CONNECT_TIMEOUT).isEqualTo(Duration.ofSeconds(5));
	}

}
