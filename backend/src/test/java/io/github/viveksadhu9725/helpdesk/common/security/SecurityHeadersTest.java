package io.github.viveksadhu9725.helpdesk.common.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

import io.github.viveksadhu9725.helpdesk.IntegrationTest;

/**
 * The security headers every response carries, asserted on real responses rather than on the
 * configuration that is supposed to produce them.
 *
 * <p>Two of these - {@code X-Content-Type-Options} and {@code X-Frame-Options} - are Spring
 * Security's own defaults, so the tests for them are guards against somebody switching the defaults
 * off rather than claims about code in this repository. The other two are configured in
 * {@link SecurityConfig}, and the hosted demo was missing both until H-021.
 *
 * <p>The checks run against an API response and against the Swagger UI page, because the page is the
 * one thing a visitor is asked to click and a policy that breaks it breaks the demo.
 */
@IntegrationTest
class SecurityHeadersTest {

	private static final String SWAGGER_UI = "/swagger-ui/index.html";

	@Autowired
	private MockMvcTester mvc;

	@Test
	void everyResponseRefusesContentTypeSniffing() {
		assertThat(mvc.get().uri("/actuator/health")).headers().hasValue("X-Content-Type-Options", "nosniff");
		assertThat(mvc.get().uri(SWAGGER_UI)).headers().hasValue("X-Content-Type-Options", "nosniff");
	}

	@Test
	void everyResponseRefusesToBeFramed() {
		assertThat(mvc.get().uri("/actuator/health")).headers().hasValue("X-Frame-Options", "DENY");
		assertThat(mvc.get().uri(SWAGGER_UI)).headers().hasValue("X-Frame-Options", "DENY");
	}

	@Test
	void everyResponseSendsNoReferrer() {
		assertThat(mvc.get().uri("/actuator/health")).headers().hasValue("Referrer-Policy", "no-referrer");
		assertThat(mvc.get().uri(SWAGGER_UI)).headers().hasValue("Referrer-Policy", "no-referrer");
	}

	@Test
	void everyResponseCarriesTheContentSecurityPolicy() {
		assertThat(mvc.get().uri("/actuator/health")).headers()
			.hasValue("Content-Security-Policy", SecurityConfig.CONTENT_SECURITY_POLICY);
		assertThat(mvc.get().uri(SWAGGER_UI)).headers()
			.hasValue("Content-Security-Policy", SecurityConfig.CONTENT_SECURITY_POLICY);
	}

	/**
	 * Every directive compared whole, so the policy cannot be widened without this going red.
	 * Written this way on purpose: asserting that the policy {@code contains} each directive lets
	 * {@code img-src 'self' data:} quietly become {@code img-src 'self' data: *} and still pass,
	 * because the old value is a prefix of the new one. Splitting on the separator and comparing
	 * the whole set closes that.
	 *
	 * <p>Asserting the header against the constant, as the test above does, only proves it arrives.
	 * This is what says the constant is worth sending. It needs no server, but it lives here beside
	 * the tests that do, because it is the same subject.
	 */
	@Test
	void theContentSecurityPolicyClosesWhatItShould() {
		assertThat(SecurityConfig.CONTENT_SECURITY_POLICY.split("; "))
			.containsExactly("default-src 'self'",
					"script-src 'self'",
					"style-src 'self' 'unsafe-inline'",
					"img-src 'self' data:",
					"font-src 'self'",
					"connect-src 'self'",
					"object-src 'none'",
					"base-uri 'self'",
					"form-action 'self'",
					"frame-ancestors 'none'");
	}

	/**
	 * Swagger UI has to keep working under that policy, and this test does <em>not</em> prove that.
	 * It proves four URLs answer from this origin, which is the floor rather than the check: it
	 * never reads {@code index.html}, so it cannot speak for what the page actually pulls, and a
	 * webjar rewritten to load from a CDN would leave these four answering and this test green.
	 * Whether the page renders is checked in a browser and recorded in D79.
	 */
	@Test
	void swaggerUiAndItsFilesAreServedFromThisOrigin() {
		assertThat(mvc.get().uri(SWAGGER_UI)).hasStatusOk();
		assertThat(mvc.get().uri("/swagger-ui/swagger-ui-bundle.js")).hasStatusOk();
		assertThat(mvc.get().uri("/swagger-ui/swagger-ui.css")).hasStatusOk();
		assertThat(mvc.get().uri("/v3/api-docs")).hasStatusOk();
	}

}
