package io.github.viveksadhu9725.helpdesk.ai;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.Test;

/**
 * The waits themselves. {@link AiClientTest} shortens them so that a timeout can be seen in a
 * second rather than in half a minute; this is where the real numbers are checked, because the
 * relationship between them is the whole point and it is easy to break by a well-meaning edit.
 */
class AiClientTimeoutsTest {

	/** What the AI service gives a generation before it gives up and answers 503 itself. */
	private static final Duration AI_SERVICE_GENERATION_DEADLINE = Duration.ofSeconds(20);

	/**
	 * What the AI service gives itself to index one document: {@code INGEST_TIMEOUT_SECONDS} there,
	 * which that service computes from the largest document it accepts and the worst case number of
	 * embedding batches it would take. Written here as the plain number because the two services are
	 * deployed separately and nothing but a line like this can hold them together; the AI service has
	 * tests of its own that keep its number and its caps in step.
	 */
	private static final Duration AI_SERVICE_INGEST_DEADLINE = Duration.ofSeconds(105);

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
	void holdsNoRequestSomebodyIsWaitingForLongerThanHalfAMinute() {
		assertThat(AiClient.READ_TIMEOUT).isEqualTo(Duration.ofSeconds(25));
		assertThat(AiClient.CONNECT_TIMEOUT).isEqualTo(Duration.ofSeconds(5));
	}

	@Test
	void waitsLongerForADocumentThanTheAiServiceWaitsToIndexOne() {
		// The same rule as for a generation and for the same reason - the side doing the work gives up
		// first - but around a deadline nearly five times as long, because indexing embeds every chunk
		// of a document rather than answering one question.
		assertThat(AiClient.KB_INGEST_READ_TIMEOUT).isGreaterThan(AI_SERVICE_INGEST_DEADLINE);
		assertThat(AiClient.KB_INGEST_READ_TIMEOUT.minus(AI_SERVICE_INGEST_DEADLINE))
			.isGreaterThanOrEqualTo(Duration.ofSeconds(5));
	}

	@Test
	void keepsTheLongWaitWellAwayFromTheWaitSomebodyIsSittingThrough() {
		// Two numbers, on purpose, named so that neither can be reused for the other. If a request a
		// person is waiting for were ever given the indexing wait, a model that stalled would leave
		// somebody looking at a spinner for nearly two minutes.
		assertThat(AiClient.KB_INGEST_READ_TIMEOUT).isGreaterThan(AiClient.READ_TIMEOUT.multipliedBy(3));
	}

	@Test
	void givesUpOnAnIndexingCallBeforeTheDocumentCouldBeSentASecondTime() {
		// Nobody is waiting on this call, so the only thing a long wait costs is one thread of the kb
		// pool - but it must still end. Two minutes is the number to beat: that is roughly how long a
		// reindex an admin clicks twice would take to come round again.
		assertThat(AiClient.KB_INGEST_READ_TIMEOUT).isLessThan(Duration.ofMinutes(2));
	}

}
