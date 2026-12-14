package io.github.viveksadhu9725.helpdesk;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.context.ActiveProfiles;

/**
 * Which address the application believes a request came from when a proxy sits in front of it.
 *
 * <p>It matters because the login rate limit counts failed attempts per client address and email.
 * Without forwarded-header support the application sees the proxy, so either every visitor shares
 * one allowance, or - if the proxy answers from a pool of addresses - the count never reaches the
 * limit and there is effectively no rate limit at all.
 *
 * <p>These tests need a real Tomcat: the valve that reads the header is part of the server, and
 * MockMvc does not run it. They read the resolved address back through the rate limiter itself,
 * because that is the only thing the API exposes it through: two requests that share an allowance
 * were seen as the same client, and two that do not were seen as different ones.
 *
 * <p><strong>The deployment does not set this.</strong> Here the peer is loopback, which Tomcat
 * trusts by default, so the valve runs and these tests pass. On the live platform the proxy reaches
 * the container from outside every range Tomcat trusts, so the valve never runs and asking for
 * {@code web-server} changes nothing - measured, see D76. The production profile leaves the setting
 * out altogether, which is deliberately different from {@code none}, and the last test pins that.
 *
 * <p>Keeping the three behavioural tests is the point rather than an oversight: they are the control
 * that makes the live result a statement about the platform instead of a guess. The mechanism does
 * what it claims when the peer is trusted, so what failed on the deployment is the trust check, not
 * the reading of the header.
 *
 * <p>The addresses used here are the documentation ranges of RFC 5737, which are never routed, plus
 * {@code 10.0.0.9} for a private hop.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT,
		properties = "server.request.header.forwarded.strategy=web-server")
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class ForwardedHeadersTest {

	/** The limit itself: five attempts in a minute are allowed, the sixth is refused. */
	private static final int ALLOWED_ATTEMPTS = 5;

	private static final int UNAUTHORIZED = 401;

	private static final int RATE_LIMITED = 429;

	private final HttpClient http = HttpClient.newHttpClient();

	@LocalServerPort
	private int port;

	@Test
	void twoVisitorsBehindTheProxyEachHaveTheirOwnAllowance() throws Exception {
		String email = unknownEmail();

		useUpTheAllowance(email, "203.0.113.5");

		assertThat(failedLogin(email, "203.0.113.5")).isEqualTo(RATE_LIMITED);
		assertThat(failedLogin(email, "198.51.100.9")).isEqualTo(UNAUTHORIZED);
	}

	@Test
	void anEntryTheClientPutInTheHeaderItselfIsIgnored() throws Exception {
		String email = unknownEmail();

		useUpTheAllowance(email, "203.0.113.5");

		// The visitor at 203.0.113.5 claims to be someone else. The proxy appends its real address
		// to the right of whatever arrived, so the forged entry sits on the left and is skipped.
		assertThat(failedLogin(email, "198.51.100.9, 203.0.113.5")).isEqualTo(RATE_LIMITED);
	}

	@Test
	void aPrivateHopTheProxyAppendsIsSkipped() throws Exception {
		String email = unknownEmail();

		useUpTheAllowance(email, "203.0.113.5, 10.0.0.9");

		// 10.0.0.9 is one of the internal ranges, so the address in front of it is the client.
		assertThat(failedLogin(email, "203.0.113.5")).isEqualTo(RATE_LIMITED);
	}

	/**
	 * The production profile must not set this at all, which is a third state and not a synonym for
	 * {@code none}: {@code ForwardedHeaderStrategy.get} falls back to {@code adaptDeprecated(null)},
	 * which returns {@code null}, and Boot then decides - on the deployment that turns forwarded-header
	 * support on. Setting {@code none} explicitly switched it off and took the scheme with it, so
	 * {@code /v3/api-docs} advertised {@code http://} while Swagger UI was served over {@code https},
	 * and the browser blocked every "Try it out". See D76.
	 */
	@Test
	void theProductionProfileLeavesTheForwardedStrategyUnset() throws IOException {
		assertThat(productionSetting("server.request.header.forwarded.strategy")).isNull();
		assertThat(productionSetting("server.forward-headers-strategy")).isNull();
	}

	private void useUpTheAllowance(String email, String forwardedFor) throws Exception {
		for (int attempt = 0; attempt < ALLOWED_ATTEMPTS; attempt++) {
			assertThat(failedLogin(email, forwardedFor)).isEqualTo(UNAUTHORIZED);
		}
	}

	/** One login that cannot succeed, so only the rate limit decides the answer. */
	private int failedLogin(String email, String forwardedFor) throws Exception {
		HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/auth/login"))
			.header("Content-Type", "application/json")
			.header("X-Forwarded-For", forwardedFor)
			.POST(HttpRequest.BodyPublishers
				.ofString("{\"email\":\"" + email + "\",\"password\":\"Not-the-password-2026\"}"))
			.build();
		return http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
	}

	/** An email no account has, so every attempt fails on the password and none can be locked out. */
	private static String unknownEmail() {
		return "forwarded-" + UUID.randomUUID() + "@northbridge.example";
	}

	private static String productionSetting(String key) throws IOException {
		StandardEnvironment environment = new StandardEnvironment();
		// Both of the real environment's sources come out, and they have to: either a -D on the test
		// run or a variable spelled SERVER_REQUEST_HEADER_FORWARDED_STRATEGY would be read before the
		// file and the test would be asserting the machine it runs on instead of application-prod.yml.
		environment.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
		environment.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
		new YamlPropertySourceLoader().load("application-prod.yml", new ClassPathResource("application-prod.yml"))
			.forEach(environment.getPropertySources()::addLast);
		return environment.getProperty(key);
	}

}
