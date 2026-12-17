package io.github.viveksadhu9725.helpdesk.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import io.github.viveksadhu9725.helpdesk.TestUsers;
import io.github.viveksadhu9725.helpdesk.TestcontainersConfiguration;
import io.github.viveksadhu9725.helpdesk.common.correlation.CorrelationId;
import io.github.viveksadhu9725.helpdesk.user.Role;
import tools.jackson.databind.json.JsonMapper;

/**
 * An admin uploads a policy document and, with nobody asking for it, the document comes back indexed
 * - against a real database and a real HTTP call to something standing in for the AI service.
 *
 * <p>The same shape as {@code TicketClassificationFlowTest} and for the same reasons, and the same
 * stub, because the stub can be told to stop halfway. That is what makes the ordering assertion
 * possible without a sleep: while a call is held there the background thread is blocked inside it, so
 * whatever another database connection can see at that moment is exactly what was committed before
 * the call went out.
 *
 * <p>Pays for a context of its own, like the classification flow, because it is one of the two tests
 * with the AI switched on.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import({ TestcontainersConfiguration.class, TestUsers.class })
class KbIndexingFlowTest {

	private static final String TOKEN = "a-secret-for-this-test-only";

	private static final String URL = "/api/v1/kb/documents";

	private static final byte[] A_POLICY = """
			# Fees and refunds

			Fees are due by the tenth of the month.

			A refund is paid within 14 days of approval.
			""".getBytes(StandardCharsets.UTF_8);

	/** Started before the context, because the context needs its address. */
	private static final StubAiService AI_SERVICE = new StubAiService();

	static {
		AI_SERVICE.start();
	}

	/** How long to wait for work that happens on another thread. Generous: it is only ever reached. */
	private static final Duration SOON = Duration.ofSeconds(15);

	@DynamicPropertySource
	static void pointTheBackendAtTheStub(DynamicPropertyRegistry registry) {
		registry.add("helpdesk.ai.enabled", () -> true);
		registry.add("helpdesk.ai.service-url", AI_SERVICE::baseUrl);
		registry.add("helpdesk.ai.internal-token", () -> TOKEN);
	}

	@AfterAll
	static void stopTheStub() {
		AI_SERVICE.stop();
	}

	@Autowired
	private MockMvcTester mvc;

	@Autowired
	private TestUsers testUsers;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JsonMapper json;

	@Autowired
	private KbIndexer indexer;

	private String admin;

	@BeforeEach
	void anAdminAndAnAiServiceThatAnswers() {
		this.admin = this.testUsers.bearer(Role.ADMIN);
		AI_SERVICE.answerWith("{\"chunks\":5}");
	}

	@Test
	void theIndexerReallyRunsOnItsOwnPoolAndNotOnTheRequestThread() {
		// @Async only does anything while something in the context switches it on. Were @EnableAsync
		// ever moved or removed, indexing would quietly become part of uploading: the admin would
		// wait nearly two minutes for a large document, and every other test here would still pass.
		// A proxy around this bean is the cheapest proof that the annotation is doing something.
		assertThat(AopUtils.isAopProxy(this.indexer)).as("KbIndexer is not proxied, so @Async does nothing").isTrue();
	}

	@Test
	void anUploadedDocumentIsIndexedWithNobodyAskingForIt() {
		long id = idOf(upload("Fees and refunds", "fees.md", MediaType.TEXT_MARKDOWN_VALUE, A_POLICY));

		await().atMost(SOON).untilAsserted(() -> {
			assertThat(statusOf(id)).isEqualTo("INDEXED");
			assertThat(chunkCountOf(id)).isEqualTo(5);
			assertThat(errorOf(id)).isNull();
		});
		assertThat(AI_SERVICE.paths()).contains("/v1/kb/documents");
		assertThat(AI_SERVICE.contentTypes().getFirst()).startsWith(MediaType.MULTIPART_FORM_DATA_VALUE);
		assertThat(AI_SERVICE.tokens()).containsOnly(TOKEN);
	}

	@Test
	void sendsTheDocumentAsAFormCarryingItsIdTitleAndFile() {
		long id = idOf(upload("Fees and refunds", "fees.md", MediaType.TEXT_MARKDOWN_VALUE, A_POLICY));

		await().atMost(SOON).until(() -> !AI_SERVICE.requests().isEmpty());

		String form = AI_SERVICE.requests().getFirst();
		assertThat(form).contains("name=\"documentId\"")
			.contains(String.valueOf(id))
			.contains("name=\"title\"")
			.contains("Fees and refunds")
			// The file part needs its own name and type, which is how the AI service knows to read it
			// as text rather than with pypdf.
			.contains("name=\"file\"; filename=\"fees.md\"")
			.contains("Content-Type: text/markdown")
			.contains("A refund is paid within 14 days of approval.");
	}

	@Test
	void theDocumentIsStoredAndCommittedAsPendingBeforeTheCallGoesOut() throws Exception {
		// The reason the three transactions are three. A crash while the AI service has the document
		// must leave a row that says somebody tried, not one that looks as though nobody did - and
		// the upload has already been answered, so there is nothing left to roll back onto.
		AI_SERVICE.holdTheNextCall();

		long id = idOf(upload("Fees and refunds", "fees.md", MediaType.TEXT_MARKDOWN_VALUE, A_POLICY));
		AI_SERVICE.awaitACall();

		// Read while the call is held: the background thread cannot have moved past it.
		assertThat(statusOf(id)).isEqualTo("PENDING");
		assertThat(chunkCountOf(id)).isZero();

		AI_SERVICE.letItAnswer();
		await().atMost(SOON).untilAsserted(() -> assertThat(statusOf(id)).isEqualTo("INDEXED"));
	}

	@Test
	void theCorrelationIdOfTheUploadSurvivesTheHopToTheBackgroundThread() {
		// One upload, two services, one id in both sets of logs. The id is put in the MDC by a filter
		// on the request thread, and MdcTaskDecorator is what carries it onto the kb pool; without it
		// the AI service's logs for this call could not be found from the upload's.
		String correlationId = "kb-upload-" + System.nanoTime();

		idOf(mvc.post()
			.uri(URL)
			.multipart()
			.file(new MockMultipartFile("file", "fees.md", MediaType.TEXT_MARKDOWN_VALUE, A_POLICY))
			.param("title", "Fees and refunds")
			.header(HttpHeaders.AUTHORIZATION, this.admin)
			.header(CorrelationId.HEADER, correlationId)
			.exchange());

		await().atMost(SOON).until(() -> !AI_SERVICE.correlationIds().isEmpty());
		assertThat(AI_SERVICE.correlationIds()).containsOnly(correlationId);
	}

	@Test
	void aDocumentTheAiServiceRefusesSaysWhyInWordsAnAdminCanActOn() {
		AI_SERVICE.refuseWith(422, "{\"code\":\"DOCUMENT_UNREADABLE\",\"detail\":\"There is no text in this PDF.\"}");

		long id = idOf(upload("Scanned leaflet", "leaflet.pdf", MediaType.APPLICATION_PDF_VALUE,
				"%PDF-1.7\nnothing readable\n".getBytes(StandardCharsets.UTF_8)));

		await().atMost(SOON).untilAsserted(() -> {
			assertThat(statusOf(id)).isEqualTo("FAILED");
			// This application's sentence, not the other service's: a message shown to a person is one
			// this side controls.
			assertThat(errorOf(id)).isEqualTo(KbIndexer.UNREADABLE);
		});
		assertThat(chunkCountOf(id)).isZero();
	}

	@Test
	void aServiceThatIsSimplyDownIsNotTheAdminsFaultAndSaysSo() {
		AI_SERVICE.failEveryCall();

		long id = idOf(upload("Fees and refunds", "fees.md", MediaType.TEXT_MARKDOWN_VALUE, A_POLICY));

		await().atMost(SOON).untilAsserted(() -> {
			assertThat(statusOf(id)).isEqualTo("FAILED");
			assertThat(errorOf(id)).isEqualTo(KbIndexer.NOT_INDEXED_YET);
		});
	}

	@Test
	void reindexingAFailedDocumentPutsItBackToPendingAndThenIndexesIt() {
		AI_SERVICE.failEveryCall();
		long id = idOf(upload("Fees and refunds", "fees.md", MediaType.TEXT_MARKDOWN_VALUE, A_POLICY));
		await().atMost(SOON).untilAsserted(() -> assertThat(statusOf(id)).isEqualTo("FAILED"));
		AI_SERVICE.answerWith("{\"chunks\":4}");

		MvcTestResult result = mvc.post()
			.uri(URL + "/" + id + "/reindex")
			.header(HttpHeaders.AUTHORIZATION, this.admin)
			.exchange();

		assertThat(result).hasStatusOk();
		await().atMost(SOON).untilAsserted(() -> {
			assertThat(statusOf(id)).isEqualTo("INDEXED");
			assertThat(chunkCountOf(id)).isEqualTo(4);
			assertThat(errorOf(id)).isNull();
		});
	}

	@Test
	void answeringTheAdminNeverWaitsForTheAiService() {
		// The upload is answered while the AI service is still holding the call. This is the whole
		// reason the read timeout on that path may be nearly two minutes.
		AI_SERVICE.holdTheNextCall();

		MvcTestResult result = upload("Fees and refunds", "fees.md", MediaType.TEXT_MARKDOWN_VALUE, A_POLICY);

		assertThat(result).hasStatus(HttpStatus.CREATED);
		assertThat(this.json.readTree(result.getResponse().getContentAsByteArray()).get("status").asString())
			.isEqualTo("PENDING");
		AI_SERVICE.letItAnswer();
	}

	// --- helpers ---

	private MvcTestResult upload(String title, String filename, String contentType, byte[] content) {
		return mvc.post()
			.uri(URL)
			.multipart()
			.file(new MockMultipartFile("file", filename, contentType, content))
			.param("title", title)
			.header(HttpHeaders.AUTHORIZATION, this.admin)
			.exchange();
	}

	private long idOf(MvcTestResult result) {
		assertThat(result).hasStatus(HttpStatus.CREATED);
		return this.json.readTree(result.getResponse().getContentAsByteArray()).get("id").asLong();
	}

	private String statusOf(long id) {
		return row(id).get("status").toString();
	}

	private int chunkCountOf(long id) {
		return ((Number) row(id).get("chunk_count")).intValue();
	}

	private String errorOf(long id) {
		Object message = row(id).get("error_message");
		return message == null ? null : message.toString();
	}

	/** Read with a fresh query every time, so nothing is answered out of a stale session. */
	private Map<String, Object> row(long id) {
		return this.jdbc.queryForMap("select status, chunk_count, error_message from kb_documents where id = ?", id);
	}

}
