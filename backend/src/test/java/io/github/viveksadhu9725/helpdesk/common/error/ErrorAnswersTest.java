package io.github.viveksadhu9725.helpdesk.common.error;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import io.github.viveksadhu9725.helpdesk.IntegrationTest;
import io.github.viveksadhu9725.helpdesk.TestUsers;
import io.github.viveksadhu9725.helpdesk.common.correlation.CorrelationId;
import io.github.viveksadhu9725.helpdesk.user.Role;

/**
 * What a caller is told when something goes wrong: a problem detail with a code they can act on, a
 * correlation id they can quote, and nothing about how the application is built.
 */
@IntegrationTest
class ErrorAnswersTest {

	@Autowired
	private MockMvcTester mvc;

	@Autowired
	private TestUsers testUsers;

	/**
	 * Spring Boot answered this path with {@code {"timestamp":"...","status":999,"error":"None"}} -
	 * not a problem detail, no code, and a status that is not a status.
	 */
	@Test
	void theErrorPathAnswersWithAProblemDetailLikeEverythingElse() {
		MvcTestResult result = mvc.get().uri("/error").header(CorrelationId.HEADER, "an-error-dispatch").exchange();

		assertThat(result).hasStatus(500);
		assertThat(result).hasContentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(result).bodyJson().extractingPath("$.code").isEqualTo("INTERNAL_ERROR");
		assertThat(result).bodyJson().extractingPath("$.correlationId").isEqualTo("an-error-dispatch");
		assertThat(result).bodyJson().extractingPath("$.status").isEqualTo(500);
	}

	/** The old answer's giveaway was the literal 999, which is what this would catch coming back. */
	@Test
	void theErrorPathNeverAnswersWithANonStatus() {
		assertThat(mvc.get().uri("/error")).bodyText().doesNotContain("999").doesNotContain("\"error\"");
	}

	/**
	 * An unknown path under the API used to be answered "No static resource api/v1/nope.", which
	 * names machinery the caller has no business knowing about and hands the path back to them.
	 */
	@Test
	void anUnknownPathSaysNothingAboutStaticResources() {
		// Signed in, because an anonymous caller is refused before the path is ever looked up.
		MvcTestResult result = mvc.get()
			.uri("/api/v1/nope")
			.header("Authorization", testUsers.bearer(Role.CUSTOMER))
			.exchange();

		assertThat(result).bodyText().doesNotContain("static resource").doesNotContain("api/v1/nope");
		assertThat(result).bodyJson().extractingPath("$.code").isEqualTo("NOT_FOUND");
	}

	/**
	 * A sweep rather than a specific case: whatever the detail says, it must not read like something
	 * out of the source tree. A package name or a {@code SELECT} in an answer is a leak however it
	 * got there.
	 *
	 * <p>This one was already green before the two fixes above, so it proves nothing about them. It is
	 * here to stay green: it is the test that goes red if a later change starts handing out class
	 * names, a stack trace or a query.
	 */
	@Test
	void noErrorAnswerNamesTheApplicationsInsides() {
		String[] paths = { "/error", "/api/v1/nope", "/api/v1/tickets", "/api/v1/tickets/99999999" };

		for (String path : paths) {
			assertThat(mvc.get().uri(path)).bodyText()
				.as("the answer for %s", path)
				.doesNotContain("io.github")
				.doesNotContain("org.springframework")
				.doesNotContainIgnoringCase("exception")
				.doesNotContainIgnoringCase("select ")
				.doesNotContainIgnoringCase("at java.")
				.doesNotContainIgnoringCase("hibernate");
		}
	}

}
