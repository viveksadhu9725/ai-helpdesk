package io.github.viveksadhu9725.helpdesk.diagnostics;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import io.github.viveksadhu9725.helpdesk.IntegrationTest;
import io.github.viveksadhu9725.helpdesk.TestUsers;
import io.github.viveksadhu9725.helpdesk.user.Role;

/**
 * The temporary probe that reports what the server sees of a request's origin.
 *
 * <p>It exists to answer one question nothing else in the application can answer: what the hosting
 * platform's proxy actually puts in the forwarding headers. The tests here pin the two properties
 * that make it safe to run on a public demo - it needs a token, and it tells a caller only about
 * the caller's own request - and that it stays out of the public API document.
 */
@IntegrationTest
class RequestOriginApiTest {

	private static final String PATH = "/api/v1/diagnostics/request-origin";

	@Autowired
	private MockMvcTester mvc;

	@Autowired
	private TestUsers testUsers;

	@Test
	void anonymousCallersAreRefused() {
		assertThat(mvc.get().uri(PATH)).hasStatus(HttpStatus.UNAUTHORIZED);
	}

	/**
	 * Sign-up is public and has no rate limit, so a token by itself is not much of a gate on the
	 * public demo. Customers are refused as well, which leaves accounts a stranger created for
	 * themselves outside.
	 */
	@Test
	void customersAreRefused() {
		assertThat(mvc.get().uri(PATH).header(HttpHeaders.AUTHORIZATION, testUsers.bearer(Role.CUSTOMER)))
			.hasStatus(HttpStatus.FORBIDDEN);
	}

	@Test
	void itReportsTheAddressTheServerSeesAndTheForwardingHeadersThatArrived() {
		MvcTestResult result = mvc.get()
			.uri(PATH)
			.header(HttpHeaders.AUTHORIZATION, testUsers.bearer(Role.AGENT))
			.header("X-Forwarded-For", "203.0.113.5, 10.0.0.9")
			.header("CF-Connecting-IP", "203.0.113.5")
			.exchange();

		assertThat(result).hasStatusOk();
		assertThat(result).bodyJson().extractingPath("$.remoteAddr").asString().isNotBlank();
		assertThat(result).bodyJson()
			.extractingPath("$.forwardingHeaders['X-Forwarded-For']")
			.asArray()
			.containsExactly("203.0.113.5, 10.0.0.9");
		assertThat(result).bodyJson()
			.extractingPath("$.forwardingHeaders['CF-Connecting-IP']")
			.asArray()
			.containsExactly("203.0.113.5");
	}

	/**
	 * A proxy may append a second header of the same name instead of extending the first one, and
	 * the order of the entries is the whole question here, so every value is reported separately
	 * rather than joined.
	 */
	@Test
	void twoHeadersOfTheSameNameAreReportedSeparatelyAndInOrder() {
		MvcTestResult result = mvc.get()
			.uri(PATH)
			.header(HttpHeaders.AUTHORIZATION, testUsers.bearer(Role.AGENT))
			.header("X-Forwarded-For", "203.0.113.5")
			.header("X-Forwarded-For", "10.0.0.9")
			.exchange();

		assertThat(result).bodyJson()
			.extractingPath("$.forwardingHeaders['X-Forwarded-For']")
			.asArray()
			.containsExactly("203.0.113.5", "10.0.0.9");
	}

	@Test
	void aForwardingHeaderThatDidNotArriveIsNotReportedAsEmpty() {
		MvcTestResult result = mvc.get()
			.uri(PATH)
			.header(HttpHeaders.AUTHORIZATION, testUsers.bearer(Role.AGENT))
			.exchange();

		assertThat(result).hasStatusOk();
		assertThat(result).bodyJson().doesNotHavePath("$.forwardingHeaders['X-Forwarded-For']");
	}

	/**
	 * The header names are listed so that a header nobody thought of can still be spotted, but a
	 * value is only returned for the forwarding headers. Otherwise the probe would hand a caller
	 * their own access token back, along with anything else a proxy had added.
	 *
	 * <p>The request carries one forwarding header and one that is not, so the key set is checked
	 * against something rather than against an empty map: it has to be exactly the forwarding one.
	 * Widening the list to echo arbitrary headers fails this.
	 */
	@Test
	void itNamesEveryHeaderButOnlyReturnsTheValuesOfForwardingHeaders() throws Exception {
		String bearer = testUsers.bearer(Role.AGENT);

		MvcTestResult result = mvc.get()
			.uri(PATH)
			.header(HttpHeaders.AUTHORIZATION, bearer)
			.header("X-Forwarded-For", "203.0.113.5")
			.exchange();

		assertThat(result).hasStatusOk();
		assertThat(result).bodyJson()
			.extractingPath("$.headerNames")
			.asArray()
			.contains("authorization", "x-forwarded-for");
		assertThat(result).bodyJson()
			.extractingPath("$.forwardingHeaders")
			.asMap()
			.containsOnlyKeys("X-Forwarded-For");
		assertThat(result.getResponse().getContentAsString()).doesNotContain(bearer.substring("Bearer ".length()));
	}

	/**
	 * The second assertion is a positive control: without it this test would also pass if the
	 * document stopped being generated, or if the path expression were malformed.
	 */
	@Test
	void itIsNotInThePublicApiDocument() {
		assertThat(mvc.get().uri("/v3/api-docs")).hasStatusOk()
			.bodyJson()
			.doesNotHavePath("$.paths['" + PATH + "']");
		assertThat(mvc.get().uri("/v3/api-docs")).bodyJson().hasPath("$.paths['/api/v1/auth/login']");
	}

}
