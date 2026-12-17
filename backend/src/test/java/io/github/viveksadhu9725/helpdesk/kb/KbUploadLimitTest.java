package io.github.viveksadhu9725.helpdesk.kb;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.util.unit.DataSize;

import io.github.viveksadhu9725.helpdesk.TestUsers;
import io.github.viveksadhu9725.helpdesk.TestcontainersConfiguration;
import io.github.viveksadhu9725.helpdesk.user.Role;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * What an upload past the limit is answered with.
 *
 * <p>This needs a real server and pays for a context of its own, because the refusal happens in a
 * place MockMvc does not have. A part over {@code spring.servlet.multipart.max-file-size} is refused
 * while the request body is still being read - before any controller is entered, and before
 * {@link KbUploads} sees a byte - and what comes out is a {@code MaxUploadSizeExceededException} from
 * the servlet layer. {@code MockMultipartFile} is handed to the controller directly and never goes
 * near that code, so a MockMvc test of this would pass whatever the configuration said.
 *
 * <p>The assertion is on the body and not only on the status, which is the point: with nothing
 * mapping that exception the status is right and the body is the container's own HTML error page, so
 * a client would have to tell this one failure apart from every other one in the API by looking at
 * the content type.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import({ TestcontainersConfiguration.class, TestUsers.class })
class KbUploadLimitTest {

	private static final String BOUNDARY = "----KbUploadLimitTestBoundary";

	@LocalServerPort
	private int port;

	@Autowired
	private TestUsers testUsers;

	@Autowired
	private JsonMapper json;

	@Value("${spring.servlet.multipart.max-file-size}")
	private String configuredMaxFileSize;

	@Value("${spring.servlet.multipart.max-request-size}")
	private String configuredMaxRequestSize;

	@Test
	void theLimitInTheConfigurationIsTheLimitTheCodeChecks() {
		// Two limits for one rule: the container's, which refuses the request, and KbUploads', which
		// refuses the content. If the container's were the smaller of the two, an admin would be told
		// "too large" by a different code than the one documented; if it were much larger, the
		// application would read a file into memory only to throw it away. They are the same number
		// on purpose, and nothing but a test keeps them that way.
		assertThat(DataSize.parse(this.configuredMaxFileSize).toBytes()).isEqualTo(KbUploads.MAX_BYTES);
		// The request carries the title field and the boundaries as well as the file, so its limit is
		// the file's plus a little - and has to be the larger of the two, or the file limit could
		// never be reached.
		assertThat(DataSize.parse(this.configuredMaxRequestSize).toBytes()).isGreaterThan(KbUploads.MAX_BYTES);
	}

	@Test
	void answersAFileOverTheLimitWithTheSameShapeOfErrorAsEverythingElse() throws Exception {
		HttpResponse<String> response = upload(KbUploads.MAX_BYTES + 1024);

		assertThat(response.statusCode()).isEqualTo(413);
		assertThat(response.headers().firstValue(HttpHeaders.CONTENT_TYPE).orElseThrow())
			.startsWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
		JsonNode problem = this.json.readTree(response.body());
		assertThat(problem.get("code").asString()).isEqualTo("UPLOAD_TOO_LARGE");
		assertThat(problem.get("status").asInt()).isEqualTo(413);
		// The limit itself, so an admin does not have to guess it by bisection.
		assertThat(problem.get("detail").asString()).contains("10 MB");
		assertThat(problem.get("title").asString()).isNotBlank();
	}

	@Test
	void takesAFileOfExactlyTheLargestSizeAllowed() throws Exception {
		// The other side of the boundary. Were the container's check one byte stricter than the
		// application's, this would be refused with a code the API documents for something else.
		HttpResponse<String> response = upload(KbUploads.MAX_BYTES);

		assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
	}

	/** Posts a plain-text file of this many bytes, as a browser's form would. */
	private HttpResponse<String> upload(int bytes) throws IOException, InterruptedException {
		byte[] body = multipartBody(bytes);
		HttpRequest request = HttpRequest.newBuilder()
			.uri(URI.create("http://localhost:" + this.port + "/api/v1/kb/documents"))
			.header(HttpHeaders.AUTHORIZATION, this.testUsers.bearer(Role.ADMIN))
			.header(HttpHeaders.CONTENT_TYPE, MediaType.MULTIPART_FORM_DATA_VALUE + "; boundary=" + BOUNDARY)
			.POST(HttpRequest.BodyPublishers.ofByteArray(body))
			.build();
		try (HttpClient client = HttpClient.newHttpClient()) {
			return client.send(request, HttpResponse.BodyHandlers.ofString());
		}
	}

	/**
	 * A two-part form built by hand, because the point is what a real request over a real socket does
	 * and not what a test helper does on its way to the controller.
	 */
	private static byte[] multipartBody(int fileBytes) throws IOException {
		byte[] file = new byte[fileBytes];
		java.util.Arrays.fill(file, (byte) 'x');
		ByteArrayOutputStream body = new ByteArrayOutputStream(fileBytes + 512);
		body.write(("--" + BOUNDARY + "\r\n" + "Content-Disposition: form-data; name=\"title\"\r\n\r\n"
				+ "A very large policy\r\n" + "--" + BOUNDARY + "\r\n"
				+ "Content-Disposition: form-data; name=\"file\"; filename=\"big.txt\"\r\n"
				+ "Content-Type: text/plain\r\n\r\n").getBytes(StandardCharsets.UTF_8));
		body.write(file);
		body.write(("\r\n--" + BOUNDARY + "--\r\n").getBytes(StandardCharsets.UTF_8));
		return body.toByteArray();
	}

}
