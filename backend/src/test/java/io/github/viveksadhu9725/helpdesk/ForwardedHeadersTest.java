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
 * Which address the application believes a request came from when a proxy sits in front of it, and
 * which scheme it believes the request used.
 *
 * <p>The address matters because the login rate limit counts failed attempts per client address and
 * email. The scheme matters because {@code /v3/api-docs} advertises it and Swagger UI calls that
 * address, so getting it wrong takes the demo's one action away.
 *
 * <p><strong>What the deployment does, measured rather than assumed.</strong> The server's own
 * {@code RemoteIpValve} runs there - proven by sending an {@code X-Forwarded-For} and finding that
 * the application sees the header with the platform's rightmost entry removed and that entry sitting
 * in {@code getRemoteAddr()} instead, which is the valve's rewrite and nothing else's. But the entry
 * it lands on is the CDN's edge, out of a pool: six requests from one client gave two different
 * addresses. So the limit counted something that did not hold still, and a client's own forged entry
 * sat further left and was never reached either. The production profile therefore asks the valve for
 * {@code CF-Connecting-IP}, which the CDN sets to the real visitor and refuses to accept from a
 * client, and narrows {@code internal-proxies} to loopback. Narrowing is part of the fix, not
 * tidying: Tomcat's default trusts nine ranges including the Docker bridge's, and a peer inside a
 * trusted range gets to name its own address. See D78 for the full measurement, and
 * {@link ForwardedHeadersFromAnUntrustedPeerTest} for what an untrusted peer gets instead.
 *
 * <p>These tests need a real Tomcat: the valve is part of the server, and MockMvc does not run it.
 * They read the resolved address back through the rate limiter itself, because that is the only
 * thing the API exposes it through - two requests that share an allowance were seen as one client,
 * and two that do not were seen as two. The peer here is loopback, which Tomcat trusts, exactly as
 * on the deployment.
 *
 * <p>The addresses are the documentation ranges of RFC 5737, which are never routed.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT,
		properties = { "server.request.header.forwarded.strategy=web-server",
				"server.tomcat.remoteip.remote-ip-header=CF-Connecting-IP" })
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class ForwardedHeadersTest {

	/** The limit itself: five attempts in a minute are allowed, the sixth is refused. */
	private static final int ALLOWED_ATTEMPTS = 5;

	private static final int UNAUTHORIZED = 401;

	private static final int RATE_LIMITED = 429;

	private static final String CLIENT_IP_HEADER = "CF-Connecting-IP";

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

	/**
	 * Half of the point of reading the CDN's header instead of {@code X-Forwarded-For}: that one is
	 * whatever the client wrote plus whatever the proxies added, and now nothing reads it. Six
	 * attempts under six different forged entries still share one allowance, because the entries
	 * decide nothing.
	 *
	 * <p>Only half, deliberately: this one also passes if the valve is not installed at all, since
	 * everything then collapses onto one peer address. What it pins is that
	 * {@code X-Forwarded-For} is not read. That the CDN's header <em>is</em> read is pinned by the
	 * test above it.
	 */
	@Test
	void anXForwardedForTheClientWritesDecidesNothing() throws Exception {
		String email = unknownEmail();

		for (int attempt = 0; attempt < ALLOWED_ATTEMPTS; attempt++) {
			assertThat(failedLogin(email, "203.0.113.5", "X-Forwarded-For", "198.51.100." + attempt))
				.isEqualTo(UNAUTHORIZED);
		}

		assertThat(failedLogin(email, "203.0.113.5", "X-Forwarded-For", "198.51.100.200")).isEqualTo(RATE_LIMITED);
	}

	/**
	 * The other half of what the valve does, and the half that broke the demo for two hours in
	 * H-020d: it reads {@code X-Forwarded-Proto}, and from then on the application itself believes
	 * the request was secure. Asking for the CDN's header must not cost that.
	 *
	 * <p>What this guards is Spring's and Tomcat's behaviour under the properties this class sets
	 * itself, not the production profile - no edit to {@code application-prod.yml} can turn it red.
	 * Only {@code theProductionProfileAsksForTheValveAndTheCdnHeader} is coupled to that file.
	 *
	 * <p>The signal is {@code Strict-Transport-Security}. Spring Security writes it only on a request
	 * it considers secure, so a plain-HTTP request to a local port gets the header if, and only if,
	 * something applied {@code X-Forwarded-Proto}; the test below it sends no header and requires the
	 * opposite, which is what keeps this one from passing for free.
	 *
	 * <p>Reading {@code /v3/api-docs} back was tried first and is not a sound instrument for this:
	 * that {@code servers} URL is springdoc's own reading of the request, not the server's. Sent with
	 * the strategy set to {@code none}, where Boot does not give the valve a host header at all, the
	 * document still came back carrying the {@code X-Forwarded-Host} of the request - so something
	 * above the request object is applying those headers and the document cannot report what the
	 * application actually received.
	 */
	@Test
	void theApplicationStillSeesAForwardedRequestAsSecure() throws Exception {
		HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/actuator/health"))
			.header("X-Forwarded-Proto", "https")
			.GET()
			.build();

		HttpResponse<Void> response = http.send(request, HttpResponse.BodyHandlers.discarding());

		assertThat(response.headers().firstValue("Strict-Transport-Security")).isPresent();
	}

	/** The control for the test above: without the header the same request is not secure. */
	@Test
	void aPlainRequestWithoutTheProtocolHeaderIsNotTreatedAsSecure() throws Exception {
		HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/actuator/health"))
			.GET()
			.build();

		HttpResponse<Void> response = http.send(request, HttpResponse.BodyHandlers.discarding());

		assertThat(response.headers().firstValue("Strict-Transport-Security")).isEmpty();
	}

	/**
	 * What the production profile asks for, which is the whole point of the two settings. Writing
	 * the strategy out matters as much as its value: leaving it absent is a third state, and
	 * {@code ForwardedRequestHeadersAdapter} then falls back to {@code CloudPlatform.getActive}, so
	 * the valve would be there only for as long as this platform keeps looking like a platform Boot
	 * recognises.
	 */
	@Test
	void theProductionProfileAsksForTheValveAndTheCdnHeader() throws IOException {
		assertThat(productionSetting("server.request.header.forwarded.strategy")).isEqualTo("web-server");
		assertThat(productionSetting("server.tomcat.remoteip.remote-ip-header")).isEqualTo("CF-Connecting-IP");
		// The trusted peers are written out and are loopback only. Leaving this absent is NOT
		// equivalent: Tomcat's default trusts nine ranges, the Docker bridge's 172.16.0.0/12 among
		// them, and this profile is what the image and `docker compose --profile full` run. A peer
		// inside a trusted range gets to name its own address, which is the bug this file is about.
		assertThat(productionSetting("server.tomcat.remoteip.internal-proxies")).isEqualTo("127.0.0.1/32, ::1/128");
		assertThat(productionSetting("server.tomcat.remoteip.trusted-proxies")).isNull();
		// Setting the deprecated spelling as well is a startup failure
		// (MutuallyExclusiveConfigurationPropertiesException), so it stays absent.
		assertThat(productionSetting("server.forward-headers-strategy")).isNull();
	}

	private void useUpTheAllowance(String email, String clientIp) throws Exception {
		for (int attempt = 0; attempt < ALLOWED_ATTEMPTS; attempt++) {
			assertThat(failedLogin(email, clientIp)).isEqualTo(UNAUTHORIZED);
		}
	}

	private int failedLogin(String email, String clientIp) throws Exception {
		return send(loginRequest(email).header(CLIENT_IP_HEADER, clientIp).build());
	}

	private int failedLogin(String email, String clientIp, String extraName, String extraValue) throws Exception {
		return send(loginRequest(email).header(CLIENT_IP_HEADER, clientIp).header(extraName, extraValue).build());
	}

	/** One login that cannot succeed, so only the rate limit decides the answer. */
	private HttpRequest.Builder loginRequest(String email) {
		return HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/auth/login"))
			.header("Content-Type", "application/json")
			.POST(HttpRequest.BodyPublishers
				.ofString("{\"email\":\"" + email + "\",\"password\":\"Not-the-password-2026\"}"));
	}

	private int send(HttpRequest request) throws Exception {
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
