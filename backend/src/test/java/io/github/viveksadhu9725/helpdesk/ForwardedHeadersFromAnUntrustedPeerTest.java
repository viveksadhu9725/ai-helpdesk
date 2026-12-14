package io.github.viveksadhu9725.helpdesk;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

/**
 * The security property the whole arrangement in {@link ForwardedHeadersTest} rests on: a client
 * only gets to say where it is calling from when the <em>peer</em> - the machine that actually
 * opened the connection - is one this application trusts to speak for it.
 *
 * <p>This is worth its own server because it is the thing that went wrong. The production profile
 * asks Tomcat's valve for {@code CF-Connecting-IP}, which is safe only behind the CDN that sets it
 * and refuses to accept it from a client. Tomcat's default {@code internal-proxies} trusts nine
 * ranges - {@code 10.0.0.0/8}, {@code 192.168.0.0/16}, {@code 169.254.0.0/16}, {@code 100.64.0.0/10},
 * {@code fc00::/7}, {@code 172.16.0.0/12}, {@code ::1/128}, {@code 127.0.0.0/8}, {@code fe80::/10} -
 * and the production profile is what the published image runs and what
 * {@code docker compose --profile full up} runs, where there is no CDN and the peer is a Docker
 * bridge address inside {@code 172.16.0.0/12}. Left at the default, any client of such a deployment
 * could have named its own address: a different one per attempt evades the login rate limit
 * completely, and somebody else's address spends their allowance.
 *
 * <p>The peer in a test is always loopback, so the way to put loopback outside the trusted set is to
 * name a range that does not contain it. With that done the valve must ignore
 * {@code CF-Connecting-IP} entirely, and six attempts under six different forged addresses have to
 * fall into one allowance rather than six. Trusting loopback instead gives six separate allowances
 * and six {@code 401}s, which is what makes this test able to fail.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT,
		properties = { "server.request.header.forwarded.strategy=web-server",
				"server.tomcat.remoteip.remote-ip-header=CF-Connecting-IP",
				"server.tomcat.remoteip.internal-proxies=10.0.0.0/8" })
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class ForwardedHeadersFromAnUntrustedPeerTest {

	private static final int ALLOWED_ATTEMPTS = 5;

	private static final int UNAUTHORIZED = 401;

	private static final int RATE_LIMITED = 429;

	private final HttpClient http = HttpClient.newHttpClient();

	@LocalServerPort
	private int port;

	@Test
	void anUntrustedPeerDoesNotGetToSayWhichAllowanceItSpends() throws Exception {
		String email = "untrusted-" + UUID.randomUUID() + "@northbridge.example";

		for (int attempt = 0; attempt < ALLOWED_ATTEMPTS; attempt++) {
			assertThat(failedLogin(email, "203.0.113." + attempt)).isEqualTo(UNAUTHORIZED);
		}

		assertThat(failedLogin(email, "203.0.113.200")).isEqualTo(RATE_LIMITED);
	}

	/** One login that cannot succeed, so only the rate limit decides the answer. */
	private int failedLogin(String email, String claimedAddress) throws Exception {
		HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/auth/login"))
			.header("Content-Type", "application/json")
			.header("CF-Connecting-IP", claimedAddress)
			.POST(HttpRequest.BodyPublishers
				.ofString("{\"email\":\"" + email + "\",\"password\":\"Not-the-password-2026\"}"))
			.build();
		return http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
	}

}
