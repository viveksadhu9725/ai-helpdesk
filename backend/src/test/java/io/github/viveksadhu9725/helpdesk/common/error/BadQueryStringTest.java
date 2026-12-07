package io.github.viveksadhu9725.helpdesk.common.error;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

import io.github.viveksadhu9725.helpdesk.TestUsers;
import io.github.viveksadhu9725.helpdesk.TestcontainersConfiguration;
import io.github.viveksadhu9725.helpdesk.user.Role;

/**
 * Query strings that are not properly encoded, sent to a real Tomcat: MockMvc has no query string
 * parser that could refuse them. Uses a plain socket, because HTTP clients won't send such URLs.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import({ TestcontainersConfiguration.class, TestUsers.class })
class BadQueryStringTest {

	@LocalServerPort
	private int port;

	@Autowired
	private TestUsers testUsers;

	/** A forgotten percent sign, no hex digits, and a Latin-1 letter instead of UTF-8. */
	@ParameterizedTest
	@ValueSource(strings = { "q=100%", "q=%zz", "q=%E9cole" })
	void badlyEncodedParametersAreABadRequestNotAServerError(String query) throws IOException {
		String response = get("/api/v1/tickets?" + query);

		assertThat(response).startsWith("HTTP/1.1 400")
			.contains("\"code\":\"VALIDATION_FAILED\"", "The query string is not valid.")
			.doesNotContain("InvalidParameterException");
	}

	private String get(String uri) throws IOException {
		try (Socket socket = new Socket("localhost", port);
				OutputStream out = socket.getOutputStream();
				InputStream in = socket.getInputStream()) {
			out.write(("GET " + uri + " HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\nAuthorization: "
					+ testUsers.bearer(Role.CUSTOMER) + "\r\n\r\n")
				.getBytes(StandardCharsets.US_ASCII));
			out.flush();
			return new String(in.readAllBytes(), StandardCharsets.UTF_8);
		}
	}

}
