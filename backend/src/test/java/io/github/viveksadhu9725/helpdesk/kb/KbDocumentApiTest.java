package io.github.viveksadhu9725.helpdesk.kb;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import io.github.viveksadhu9725.helpdesk.IntegrationTest;
import io.github.viveksadhu9725.helpdesk.TestUsers;
import io.github.viveksadhu9725.helpdesk.user.Role;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The knowledge-base endpoints through the real security filter chain and a real database, with the
 * AI service switched off - which is both the default here and the state the public demo runs in.
 *
 * <p>So these tests say what an admin can do and what everyone else cannot, and they say what
 * happens to a document nobody can index: it is stored, answered for, and left {@code PENDING}.
 * Nothing fails and nothing is logged as a failure. {@code KbIndexingFlowTest} is where a running AI
 * service comes into it.
 */
@IntegrationTest
class KbDocumentApiTest {

	private static final String URL = "/api/v1/kb/documents";

	private static final byte[] A_POLICY = """
			# Fees and refunds

			Fees are due by the tenth of the month. A refund is paid within 14 days of approval.
			""".getBytes(StandardCharsets.UTF_8);

	/** Enough of a PDF to get past the magic-byte check; the AI service is the one that reads it. */
	private static final byte[] A_PDF = "%PDF-1.7\n1 0 obj\n<< >>\nendobj\n".getBytes(StandardCharsets.UTF_8);

	@Autowired
	private MockMvcTester mvc;

	@Autowired
	private TestUsers testUsers;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JsonMapper json;

	// --- who may do any of this ---

	@ParameterizedTest
	@EnumSource(value = Role.class, names = { "AGENT", "CUSTOMER" })
	void nobodyButAnAdminMayTouchTheKnowledgeBaseAtAll(Role role) {
		// Every endpoint, not just the upload: a list of the policy documents is itself something
		// only an admin should see, and a delete by an agent would quietly take the AI's source away.
		String token = testUsers.bearer(role);
		long id = idOf(upload(adminToken(), "Fees and refunds", "fees.md", MediaType.TEXT_MARKDOWN_VALUE, A_POLICY));

		assertThat(upload(token, "Mine", "mine.md", MediaType.TEXT_MARKDOWN_VALUE, A_POLICY))
			.hasStatus(HttpStatus.FORBIDDEN);
		assertThat(get(token, URL)).hasStatus(HttpStatus.FORBIDDEN);
		assertThat(get(token, URL + "/" + id)).hasStatus(HttpStatus.FORBIDDEN);
		assertThat(mvc.delete().uri(URL + "/" + id).header(HttpHeaders.AUTHORIZATION, token).exchange())
			.hasStatus(HttpStatus.FORBIDDEN);
		assertThat(mvc.post().uri(URL + "/" + id + "/reindex").header(HttpHeaders.AUTHORIZATION, token).exchange())
			.hasStatus(HttpStatus.FORBIDDEN);
	}

	@Test
	void aRequestWithNoTokenIsRefusedBeforeAnythingElse() {
		assertThat(mvc.get().uri(URL).exchange()).hasStatus(HttpStatus.UNAUTHORIZED);
	}

	// --- uploading ---

	@Test
	void storesAnUploadedDocumentAndAnswersAtOnceWithItPending() {
		MvcTestResult result = upload(adminToken(), "Fees and refunds", "fees.md", MediaType.TEXT_MARKDOWN_VALUE,
				A_POLICY);

		assertThat(result).hasStatus(HttpStatus.CREATED).hasContentType(MediaType.APPLICATION_JSON);
		JsonNode document = body(result);
		assertThat(document.get("title").asString()).isEqualTo("Fees and refunds");
		assertThat(document.get("filename").asString()).isEqualTo("fees.md");
		assertThat(document.get("contentType").asString()).isEqualTo("text/markdown");
		assertThat(document.get("sizeBytes").asInt()).isEqualTo(A_POLICY.length);
		assertThat(document.get("status").asString()).isEqualTo("PENDING");
		assertThat(document.get("chunkCount").asInt()).isZero();
		assertThat(document.get("errorMessage").isNull()).isTrue();
		assertThat(result.getResponse().getHeader(HttpHeaders.LOCATION)).isEqualTo(URL + "/"
				+ document.get("id").asLong());
	}

	@Test
	void keepsTheFileItselfAndSaysWhoUploadedItWithoutEverSendingEitherBack() {
		// The bytes are in the row - that is what the AI service is sent later - but no endpoint
		// returns them, and the response says nothing about the admin either.
		var admin = testUsers.create(Role.ADMIN);
		long id = idOf(upload(testUsers.bearer(admin), "Fees and refunds", "fees.md", MediaType.TEXT_MARKDOWN_VALUE,
				A_POLICY));

		assertThat(jdbc.queryForObject("select length(content) from kb_documents where id = ?", Integer.class, id))
			.isEqualTo(A_POLICY.length);
		assertThat(jdbc.queryForObject("select uploaded_by from kb_documents where id = ?", Long.class, id))
			.isEqualTo(admin.getId());
		assertThat(body(get(adminToken(), URL + "/" + id)).propertyNames()).doesNotContain("content", "uploadedBy");
	}

	@Test
	void refusesADocumentThatIsNotWhatItSaysItIsWithTheSameShapeAsEveryOtherBadRequest() {
		// A name of its own: these tests share a database, and another one of them uploads a real
		// hostel.pdf, so counting rows by a name both use would count that one.
		MvcTestResult result = upload(adminToken(), "Hostel rules", "renamed-spreadsheet.pdf",
				MediaType.APPLICATION_PDF_VALUE, "PK\u0003\u0004 not a pdf at all".getBytes(StandardCharsets.UTF_8));

		assertThat(result).hasStatus(HttpStatus.BAD_REQUEST)
			.hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		JsonNode problem = body(result);
		assertThat(problem.get("code").asString()).isEqualTo("VALIDATION_FAILED");
		assertThat(problem.get("errors")).anySatisfy(error -> {
			assertThat(error.get("field").asString()).isEqualTo("file");
			assertThat(error.get("message").asString()).contains("does not look like a PDF");
		});
		assertThat(jdbc.queryForObject(
				"select count(*) from kb_documents where filename = 'renamed-spreadsheet.pdf'", Integer.class))
			.as("a document that was refused must not have been stored")
			.isZero();
	}

	@Test
	void refusesAKindOfFileTheKnowledgeBaseCannotRead() {
		MvcTestResult result = upload(adminToken(), "Spreadsheet", "fees.csv", "text/csv",
				"a,b\n1,2\n".getBytes(StandardCharsets.UTF_8));

		assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
		assertThat(body(result).get("code").asString()).isEqualTo("VALIDATION_FAILED");
	}

	@Test
	void refusesAnUploadWithNoTitle() {
		MvcTestResult result = upload(adminToken(), "   ", "fees.md", MediaType.TEXT_MARKDOWN_VALUE, A_POLICY);

		assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
		assertThat(body(result).get("errors")).anySatisfy(
				error -> assertThat(error.get("field").asString()).isEqualTo("title"));
	}

	@Test
	void takesAPdfWhoseFirstBytesSaySoAndAMarkdownFileWithoutLookingInside() {
		assertThat(upload(adminToken(), "Hostel rules", "hostel.pdf", MediaType.APPLICATION_PDF_VALUE, A_PDF))
			.hasStatus(HttpStatus.CREATED);
		assertThat(upload(adminToken(), "Notes", "notes.txt", MediaType.TEXT_PLAIN_VALUE, A_POLICY))
			.hasStatus(HttpStatus.CREATED);
	}

	// --- listing, reading, deleting, reindexing ---

	@Test
	void listsTheDocumentsNewestFirstWithTheirStatusAndChunkCount() {
		String admin = adminToken();
		long older = idOf(upload(admin, "Older policy", "older.md", MediaType.TEXT_MARKDOWN_VALUE, A_POLICY));
		long newer = idOf(upload(admin, "Newer policy", "newer.md", MediaType.TEXT_MARKDOWN_VALUE, A_POLICY));

		JsonNode documents = body(get(admin, URL));

		List<Long> ids = documents.valueStream().map(document -> document.get("id").asLong()).toList();
		assertThat(ids).contains(older, newer);
		assertThat(ids.indexOf(newer)).as("newest first").isLessThan(ids.indexOf(older));
		assertThat(documents).allSatisfy(document -> {
			assertThat(document.get("status").asString()).isIn("PENDING", "INDEXED", "FAILED");
			assertThat(document.has("chunkCount")).isTrue();
		});
	}

	@Test
	void answersNotFoundForADocumentThatIsNotThere() {
		String admin = adminToken();

		assertThat(get(admin, URL + "/999999")).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(mvc.delete().uri(URL + "/999999").header(HttpHeaders.AUTHORIZATION, admin).exchange())
			.hasStatus(HttpStatus.NOT_FOUND);
		assertThat(mvc.post().uri(URL + "/999999/reindex").header(HttpHeaders.AUTHORIZATION, admin).exchange())
			.hasStatus(HttpStatus.NOT_FOUND);
	}

	@Test
	void deletingADocumentTakesItsChunksWithIt() {
		// The cascade from ai.kb_chunks is what removes them, in the same transaction, and it is the
		// only thing that does. The chunks are written straight into the table here because the AI
		// service is the one that normally writes them and it is switched off in these tests.
		String admin = adminToken();
		long id = idOf(upload(admin, "Fees and refunds", "fees.md", MediaType.TEXT_MARKDOWN_VALUE, A_POLICY));
		jdbc.update("insert into ai.kb_chunks (document_id, chunk_index, content, embedding, embedding_model) "
				+ "values (?, 0, 'Fees are due by the tenth.', ?::vector, 'hashed')", id, anEmbedding());
		assertThat(chunksOf(id)).isEqualTo(1);

		assertThat(mvc.delete().uri(URL + "/" + id).header(HttpHeaders.AUTHORIZATION, admin).exchange())
			.hasStatus(HttpStatus.NO_CONTENT);

		assertThat(chunksOf(id)).isZero();
		assertThat(get(admin, URL + "/" + id)).hasStatus(HttpStatus.NOT_FOUND);
	}

	@Test
	void reindexingPutsADocumentBackToPendingAndForgetsWhatWentWrongLastTime() {
		String admin = adminToken();
		long id = idOf(upload(admin, "Fees and refunds", "fees.md", MediaType.TEXT_MARKDOWN_VALUE, A_POLICY));
		jdbc.update("update kb_documents set status = 'FAILED', error_message = 'No text could be read.' where id = ?",
				id);

		MvcTestResult result = mvc.post()
			.uri(URL + "/" + id + "/reindex")
			.header(HttpHeaders.AUTHORIZATION, admin)
			.exchange();

		assertThat(result).hasStatusOk();
		JsonNode document = body(result);
		assertThat(document.get("status").asString()).isEqualTo("PENDING");
		assertThat(document.get("errorMessage").isNull()).isTrue();
		assertThat(document.get("chunkCount").asInt()).isZero();
	}

	@Test
	void aDocumentStaysPendingWhileThereIsNoAiServiceToIndexIt() {
		// The whole behaviour of the deployment the public demo runs on. Nothing failed, so nothing
		// says FAILED: the document is there, it is listed, and it is waiting.
		long id = idOf(upload(adminToken(), "Fees and refunds", "fees.md", MediaType.TEXT_MARKDOWN_VALUE, A_POLICY));

		assertThat(jdbc.queryForObject("select status from kb_documents where id = ?", String.class, id))
			.isEqualTo("PENDING");
		assertThat(jdbc.queryForObject("select error_message from kb_documents where id = ?", String.class, id))
			.isNull();
		assertThat(chunksOf(id)).isZero();
	}

	// --- helpers ---

	private String adminToken() {
		return testUsers.bearer(Role.ADMIN);
	}

	private MvcTestResult upload(String token, String title, String filename, String contentType, byte[] content) {
		return mvc.post()
			.uri(URL)
			.multipart()
			.file(new MockMultipartFile("file", filename, contentType, content))
			.param("title", title)
			.header(HttpHeaders.AUTHORIZATION, token)
			.exchange();
	}

	private MvcTestResult get(String token, String url) {
		return mvc.get().uri(url).header(HttpHeaders.AUTHORIZATION, token).exchange();
	}

	private JsonNode body(MvcTestResult result) {
		return json.readTree(result.getResponse().getContentAsByteArray());
	}

	private long idOf(MvcTestResult result) {
		assertThat(result).hasStatus(HttpStatus.CREATED);
		return body(result).get("id").asLong();
	}

	private int chunksOf(long documentId) {
		return jdbc.queryForObject("select count(*) from ai.kb_chunks where document_id = ?", Integer.class,
				documentId);
	}

	/** A vector of the right width; its values mean nothing here. */
	private static String anEmbedding() {
		StringBuilder vector = new StringBuilder("[");
		for (int dimension = 0; dimension < 768; dimension++) {
			vector.append(dimension == 0 ? "" : ",").append("0.001");
		}
		return vector.append(']').toString();
	}

}
