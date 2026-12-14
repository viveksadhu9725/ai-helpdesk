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
	 * Spelled out directive by directive, so the constant cannot quietly lose one. Asserting it
	 * against itself, as the test above does, only proves the header arrives; this says what it has
	 * to contain. {@code 'unsafe-inline'} appears once and only for styles - if it ever turns up in
	 * {@code script-src}, the policy has stopped being worth having.
	 */
	@Test
	void theContentSecurityPolicyClosesWhatItShould() {
		assertThat(SecurityConfig.CONTENT_SECURITY_POLICY)
			.contains("default-src 'self'")
			.contains("script-src 'self';")
			.contains("style-src 'self' 'unsafe-inline'")
			.contains("img-src 'self' data:")
			.contains("object-src 'none'")
			.contains("base-uri 'self'")
			.contains("form-action 'self'")
			.contains("frame-ancestors 'none'")
			.doesNotContain("script-src 'self' 'unsafe-inline'")
			.doesNotContain("unsafe-eval");
	}

	/**
	 * Swagger UI has to keep working under that policy. This cannot prove a browser renders it - only
	 * a browser can - but it does prove the page and the files it pulls are same-origin, which is
	 * what {@code 'self'} allows. A webjar that started serving from a CDN would fail here.
	 */
	@Test
	void swaggerUiAndItsFilesAreServedFromThisOrigin() {
		assertThat(mvc.get().uri(SWAGGER_UI)).hasStatusOk();
		assertThat(mvc.get().uri("/swagger-ui/swagger-ui-bundle.js")).hasStatusOk();
		assertThat(mvc.get().uri("/swagger-ui/swagger-ui.css")).hasStatusOk();
		assertThat(mvc.get().uri("/v3/api-docs")).hasStatusOk();
	}

}
