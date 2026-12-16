package io.github.viveksadhu9725.helpdesk.common.correlation;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import io.github.viveksadhu9725.helpdesk.IntegrationTest;

/**
 * The correlation id as a caller meets it: on the response of any request, in the body of an error,
 * and still attached to the background work a request starts.
 */
@IntegrationTest
class CorrelationIdApiTest {

	@Autowired
	private MockMvcTester mvc;

	@Autowired
	@Qualifier("notificationExecutor")
	private ThreadPoolTaskExecutor notifications;

	@Autowired
	private CorrelationIdFilter filter;

	@Test
	void everyResponseCarriesAnId() {
		assertThat(mvc.get().uri("/actuator/health")).headers().containsHeader(CorrelationId.HEADER);
	}

	@Test
	void theIdTheCallerSentComesBack() {
		assertThat(mvc.get().uri("/actuator/health").header(CorrelationId.HEADER, "a-caller-of-ours"))
			.headers()
			.hasValue(CorrelationId.HEADER, "a-caller-of-ours");
	}

	/**
	 * The point of putting it in the body as well as the header: this is the one a person can quote.
	 * It has to be the same id, which is what the second assertion is for - two ids would be worse
	 * than one, because the log lines only know about one of them.
	 */
	@Test
	void anErrorAnswersWithTheIdInTheBodyAsWellAsTheHeader() {
		MvcTestResult result = mvc.get()
			.uri("/api/v1/tickets")
			.header(CorrelationId.HEADER, "the-one-to-quote")
			.exchange();

		assertThat(result).hasStatus(401);
		assertThat(result).headers().hasValue(CorrelationId.HEADER, "the-one-to-quote");
		assertThat(result).bodyJson().extractingPath("$.correlationId").isEqualTo("the-one-to-quote");
	}

	@Test
	void aValidationErrorCarriesItToo() {
		MvcTestResult result = mvc.post()
			.uri("/api/v1/auth/register")
			.contentType(MediaType.APPLICATION_JSON)
			.content("{}")
			.header(CorrelationId.HEADER, "bad-request-please")
			.exchange();

		assertThat(result).hasStatus(400);
		assertThat(result).bodyJson().extractingPath("$.correlationId").isEqualTo("bad-request-please");
	}

	/**
	 * The whole path a notification takes, over the two real components rather than stand-ins: the
	 * filter puts the id on the request thread, and something running inside that request hands work
	 * to the executor the {@code @Async} notification listeners use. If the decorator is ever left
	 * off that executor, this is what goes red.
	 *
	 * <p>It drives the filter directly instead of going through MockMvc, and the first version of this
	 * test did go through MockMvc and failed - submitting after the request has returned submits from
	 * a thread the filter has already cleaned up, which proves nothing about either component. Work
	 * has to be handed over <em>while</em> the request is being handled, which is what {@code @Async}
	 * does and what the chain below imitates.
	 */
	@Test
	void backgroundWorkStartedDuringARequestKeepsItsId() throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest();
		request.addHeader(CorrelationId.HEADER, "started-a-notification");
		String[] seenOnTheWorker = new String[1];

		filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> {
			try {
				notifications.submit(() -> seenOnTheWorker[0] = CorrelationId.current()).get(5, TimeUnit.SECONDS);
			}
			catch (InterruptedException | ExecutionException | TimeoutException ex) {
				throw new IllegalStateException(ex);
			}
		});

		assertThat(seenOnTheWorker[0]).isEqualTo("started-a-notification");
	}

	/**
	 * What puts the id into every log line is a property naming an MDC key, and nothing fails if that
	 * name and the constant drift apart - the lines would simply go out empty. So the two are pinned
	 * to each other here.
	 */
	@Test
	void theLogPatternReadsTheSameMdcKeyTheFilterWrites() throws IOException {
		StandardEnvironment environment = new StandardEnvironment();
		new YamlPropertySourceLoader().load("application.yml", new ClassPathResource("application.yml"))
			.forEach(environment.getPropertySources()::addLast);

		assertThat(environment.getProperty("logging.pattern.correlation"))
			.contains("%X{" + CorrelationId.MDC_KEY);
	}

}
