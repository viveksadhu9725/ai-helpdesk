package io.github.viveksadhu9725.helpdesk.ai;

import static com.github.tomakehurst.wiremock.client.WireMock.aMultipart;
import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.absent;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.delete;
import static com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.MDC;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;

import io.github.viveksadhu9725.helpdesk.ai.dto.AiMeta;
import io.github.viveksadhu9725.helpdesk.ai.dto.KbIngestRequest;
import io.github.viveksadhu9725.helpdesk.ai.dto.KbIngestResult;
import io.github.viveksadhu9725.helpdesk.common.correlation.CorrelationId;
import io.github.viveksadhu9725.helpdesk.common.error.ErrorCode;

import tools.jackson.databind.json.JsonMapper;

/**
 * The client against a stub standing in for the AI service, which is the only way to see what it
 * does when the service is slow, down, cross or talking nonsense.
 *
 * <p>The timeouts are shortened for these tests, because a test that proves what happens after 25
 * seconds by waiting 25 seconds is a test nobody runs. That the real numbers are the right ones is
 * a separate question, asked in {@link AiClientTimeoutsTest}.
 */
class AiClientTest {

	private static final String TOKEN = "a-secret-nobody-should-see-in-a-log";

	private static final String KB_DOCUMENTS = "/v1/kb/documents";

	private static final String META = """
			{"provider":"fake","models":{"chat":"scripted","embedding":"hashed"},
			 "embeddingDimensions":768,"promptVersions":{"classify":"classify_v1"}}""";

	private WireMockServer aiService;

	private AiClient client;

	@BeforeEach
	void startTheStubService() {
		this.aiService = new WireMockServer(WireMockConfiguration.options().dynamicPort());
		this.aiService.start();
		this.client = clientFor(this.aiService.baseUrl());
	}

	@AfterEach
	void stopEverything() {
		if (this.client != null) {
			this.client.close();
		}
		this.aiService.stop();
		MDC.clear();
	}

	@Test
	void readsTheAnswerOfAServiceThatIsWorking() {
		this.aiService.stubFor(get(urlEqualTo("/v1/meta")).willReturn(okJson(META)));

		AiMeta meta = this.client.meta();

		assertThat(meta.provider()).isEqualTo("fake");
		assertThat(meta.models().chat()).isEqualTo("scripted");
		assertThat(meta.models().embedding()).isEqualTo("hashed");
		assertThat(meta.embeddingDimensions()).isEqualTo(768);
		assertThat(meta.promptVersions()).containsEntry("classify", "classify_v1");
		assertThat(meta.shortDescription()).isEqualTo("fake (scripted)");
	}

	@Test
	void sendsTheSharedSecretOnEveryCall() {
		this.aiService.stubFor(get(urlEqualTo("/v1/meta")).willReturn(okJson(META)));

		this.client.meta();
		this.client.meta();

		this.aiService.verify(2, getRequestedFor(urlEqualTo("/v1/meta")).withHeader(AiClient.TOKEN_HEADER,
				equalTo(TOKEN)));
	}

	@Test
	void sendsTheCorrelationIdOfTheRequestThatCausedTheCall() {
		MDC.put(CorrelationId.MDC_KEY, "abc-123");
		this.aiService.stubFor(get(urlEqualTo("/v1/meta")).willReturn(okJson(META)));

		this.client.meta();

		this.aiService.verify(getRequestedFor(urlEqualTo("/v1/meta")).withHeader(CorrelationId.HEADER,
				equalTo("abc-123")));
	}

	@Test
	void readsTheCorrelationIdAtEachCallRatherThanOnceWhenTheClientWasBuilt() {
		this.aiService.stubFor(get(urlEqualTo("/v1/meta")).willReturn(okJson(META)));

		MDC.put(CorrelationId.MDC_KEY, "first-request");
		this.client.meta();
		MDC.put(CorrelationId.MDC_KEY, "second-request");
		this.client.meta();

		this.aiService.verify(getRequestedFor(urlEqualTo("/v1/meta")).withHeader(CorrelationId.HEADER,
				equalTo("first-request")));
		this.aiService.verify(getRequestedFor(urlEqualTo("/v1/meta")).withHeader(CorrelationId.HEADER,
				equalTo("second-request")));
	}

	@Test
	void sendsNoCorrelationIdHeaderWhenThereIsNoRequestBehindTheCall() {
		// Startup work and scheduled jobs have no correlation id. An empty header would be worse
		// than none: the AI service would log a blank value as though it meant something.
		this.aiService.stubFor(get(urlEqualTo("/v1/meta")).willReturn(okJson(META)));

		this.client.meta();

		this.aiService.verify(getRequestedFor(urlEqualTo("/v1/meta")).withHeader(CorrelationId.HEADER, absent()));
	}

	@Test
	void turnsAnAnswerThatNeverArrivesIntoOneThatSaysTheServiceWasTooSlow() {
		this.aiService.stubFor(get(urlEqualTo("/v1/meta"))
			.willReturn(okJson(META).withFixedDelay((int) Duration.ofSeconds(5).toMillis())));

		assertThatExceptionOfType(AiUnavailableException.class).isThrownBy(this.client::meta)
			.withMessage(AiUnavailableException.TOO_SLOW);
	}

	@Test
	void turnsAServiceThatIsNotThereIntoOneThatSaysItCannotBeReached() {
		try (AiClient pointedAtNothing = clientFor("http://localhost:" + aPortNothingIsListeningOn())) {
			assertThatExceptionOfType(AiUnavailableException.class).isThrownBy(pointedAtNothing::meta)
				.withMessage(AiUnavailableException.UNREACHABLE);
		}
	}

	@ParameterizedTest
	@ValueSource(ints = { 500, 502, 503 })
	void turnsAFailureOfTheServiceIntoOneThatSaysItReportedAProblem(int status) {
		this.aiService.stubFor(get(urlEqualTo("/v1/meta"))
			.willReturn(aResponse().withStatus(status).withHeader("Content-Type", "application/json").withBody(
					"{\"code\":\"AI_UNAVAILABLE\",\"detail\":\"the model timed out\"}")));

		assertThatExceptionOfType(AiUnavailableException.class).isThrownBy(this.client::meta)
			.withMessage(AiUnavailableException.FAILED);
	}

	@Test
	void turnsAWrongSharedSecretIntoARejection() {
		this.aiService.stubFor(get(urlEqualTo("/v1/meta")).willReturn(aResponse().withStatus(401)
			.withHeader("Content-Type", "application/json")
			.withBody("{\"code\":\"UNAUTHORIZED\",\"detail\":\"the internal token is missing or wrong\"}")));

		assertThatExceptionOfType(AiUnavailableException.class).isThrownBy(this.client::meta)
			.withMessage(AiUnavailableException.REJECTED);
	}

	@ParameterizedTest
	@ValueSource(ints = { 400, 403, 404, 422 })
	void turnsAnyOtherRejectionIntoTheSameAnswer(int status) {
		this.aiService.stubFor(get(urlEqualTo("/v1/meta")).willReturn(aResponse().withStatus(status)));

		assertThatExceptionOfType(AiUnavailableException.class).isThrownBy(this.client::meta)
			.withMessage(AiUnavailableException.REJECTED);
	}

	@Test
	void turnsABodyThatIsNotJsonIntoOneThatSaysItCouldNotBeRead() {
		this.aiService.stubFor(get(urlEqualTo("/v1/meta")).willReturn(okJson("{\"provider\": ")));

		assertThatExceptionOfType(AiUnavailableException.class).isThrownBy(this.client::meta)
			.withMessage(AiUnavailableException.UNREADABLE);
	}

	@Test
	void turnsAnAnswerOfTheWrongShapeIntoOneThatSaysItCouldNotBeRead() {
		this.aiService.stubFor(get(urlEqualTo("/v1/meta")).willReturn(okJson("[\"not an object at all\"]")));

		assertThatExceptionOfType(AiUnavailableException.class).isThrownBy(this.client::meta)
			.withMessage(AiUnavailableException.UNREADABLE);
	}

	@Test
	void turnsAnEmptyAnswerIntoOneThatSaysItCouldNotBeRead() {
		this.aiService.stubFor(get(urlEqualTo("/v1/meta"))
			.willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")));

		assertThatExceptionOfType(AiUnavailableException.class).isThrownBy(this.client::meta)
			.withMessage(AiUnavailableException.UNREADABLE);
	}

	@Test
	void answersEveryFailureWithTheOneCodeAClientCanActOn() {
		this.aiService.stubFor(get(urlEqualTo("/v1/meta")).willReturn(aResponse().withStatus(500)));

		AiUnavailableException thrown = org.assertj.core.api.Assertions
			.catchThrowableOfType(AiUnavailableException.class, this.client::meta);

		assertThat(thrown.getCode()).isEqualTo(ErrorCode.AI_UNAVAILABLE);
		assertThat(thrown.getStatus().value()).isEqualTo(503);
	}

	@Test
	void keepsTheAddressTheClassNamesAndTheStackOutOfWhatTheCallerIsTold() {
		this.aiService.stubFor(get(urlEqualTo("/v1/meta")).willReturn(aResponse().withStatus(500)));
		String port = String.valueOf(this.aiService.port());

		AiUnavailableException thrown = org.assertj.core.api.Assertions
			.catchThrowableOfType(AiUnavailableException.class, this.client::meta);

		assertThat(thrown.getMessage()).doesNotContain("localhost")
			.doesNotContain(port)
			.doesNotContain("/v1/meta")
			.doesNotContain("Exception")
			.doesNotContain("org.springframework")
			.doesNotContain("java.net")
			.doesNotContain("500");
	}

	@Test
	void sendsAJsonBodyWithTheSecretAndTheCorrelationIdOnAPostToo() {
		// The only converter this client has is the application's own JsonMapper, replacing the
		// defaults, so writing a body is worth exercising and not only reading one.
		MDC.put(CorrelationId.MDC_KEY, "post-request");
		this.aiService.stubFor(post(urlEqualTo("/v1/classify")).willReturn(okJson("{\"provider\":\"fake\","
				+ "\"models\":{\"chat\":\"c\",\"embedding\":\"e\"},\"embeddingDimensions\":768,"
				+ "\"promptVersions\":{}}")));

		AiMeta answer = this.client.post("/v1/classify", new ClassifyRequest("Printer jammed", 7), AiMeta.class);

		assertThat(answer.provider()).isEqualTo("fake");
		this.aiService.verify(postRequestedFor(urlEqualTo("/v1/classify"))
			.withHeader(AiClient.TOKEN_HEADER, equalTo(TOKEN))
			.withHeader(CorrelationId.HEADER, equalTo("post-request"))
			.withHeader("Content-Type", containing("application/json"))
			.withRequestBody(equalToJson("{\"title\":\"Printer jammed\",\"categoryId\":7}")));
	}

	@Test
	void speaksHttp11SoThatARequestWithABodyIsNotRefusedAsAnUpgrade() {
		// Over a plain http:// address the JDK client's default, HTTP/2, means "ask to be upgraded to
		// h2c on the first request" - and an upgrade request may not carry a body. Against a server
		// that accepts the upgrade, as the stub above does, every POST is answered with the stream
		// cancelled. The POST tests here are the real guard; this says out loud what they are
		// guarding, because the symptom looks like a network fault and nothing like this line.
		assertThat(AiClient.HTTP_VERSION).isEqualTo(java.net.http.HttpClient.Version.HTTP_1_1);
	}

	@Test
	void turnsEveryWayAPostCanFailIntoTheSameAnswerAsAGet() {
		this.aiService.stubFor(post(urlEqualTo("/v1/classify")).willReturn(aResponse().withStatus(503)));

		assertThatExceptionOfType(AiUnavailableException.class)
			.isThrownBy(() -> this.client.post("/v1/classify", new ClassifyRequest("Printer jammed", 7), AiMeta.class))
			.withMessage(AiUnavailableException.FAILED);
	}

	@Test
	void ignoresAFieldTheAiServiceAddedThatThisBackendDoesNotKnowAbout() {
		// The two services are deployed separately, so the AI service will sometimes be newer. A
		// field it adds must not take every AI feature down until the backend is released as well.
		this.aiService.stubFor(get(urlEqualTo("/v1/meta")).willReturn(okJson("{\"provider\":\"fake\","
				+ "\"models\":{\"chat\":\"scripted\",\"embedding\":\"hashed\",\"reranker\":\"new-thing\"},"
				+ "\"embeddingDimensions\":768,\"promptVersions\":{},\"somethingAddedLater\":42}")));

		AiMeta meta = this.client.meta();

		assertThat(meta.provider()).isEqualTo("fake");
		assertThat(meta.models().chat()).isEqualTo("scripted");
	}

	@Test
	void doesNotWaitForARequestNobodyIsWaitingForWhenItIsClosed() throws Exception {
		// Shutting down must not be held up by a call in flight: the application's whole shutdown
		// budget is 25 seconds, which is exactly how long one of these calls may take. A request a
		// caller has already given up on cannot be delivered anywhere.
		this.aiService.stubFor(get(urlEqualTo("/v1/meta"))
			.willReturn(okJson(META).withFixedDelay((int) Duration.ofSeconds(10).toMillis())));
		Thread caller = new Thread(() -> catchThrowable(this.client::meta));
		caller.setDaemon(true);
		caller.start();
		waitUntilTheServiceHasTheRequest();

		long startedAt = System.nanoTime();
		this.client.close();
		Duration took = Duration.ofNanos(System.nanoTime() - startedAt);

		assertThat(took).isLessThan(Duration.ofSeconds(5));
	}

	private void waitUntilTheServiceHasTheRequest() throws InterruptedException {
		for (int attempt = 0; attempt < 100; attempt++) {
			if (!this.aiService.findAll(getRequestedFor(urlEqualTo("/v1/meta"))).isEmpty()) {
				return;
			}
			Thread.sleep(50);
		}
		throw new AssertionError("The stub service never received the request");
	}

	@Test
	void sendsADocumentAsAFormWithTheFileAsAPartOfItsOwn() {
		MDC.put(CorrelationId.MDC_KEY, "upload-request");
		this.aiService.stubFor(post(urlEqualTo(KB_DOCUMENTS)).willReturn(okJson("{\"chunks\":7}")));

		KbIngestResult indexed = this.client.indexDocument(new KbIngestRequest(42, "Fees and refunds",
				"fees.md", "text/markdown", "Refunds are paid within 14 days.".getBytes(StandardCharsets.UTF_8)));

		assertThat(indexed.chunks()).isEqualTo(7);
		this.aiService.verify(postRequestedFor(urlEqualTo(KB_DOCUMENTS))
			.withHeader(AiClient.TOKEN_HEADER, equalTo(TOKEN))
			.withHeader(CorrelationId.HEADER, equalTo("upload-request"))
			.withHeader("Content-Type", containing("multipart/form-data"))
			// The AI service reads documentId and title as form fields and the file as a file, so the
			// parts have to arrive named, and the file one with its own name and type: that is how the
			// other side knows whether to read it with pypdf or as text.
			.withRequestBodyPart(aMultipart("documentId").withBody(equalTo("42")).build())
			.withRequestBodyPart(aMultipart("title").withBody(equalTo("Fees and refunds")).build())
			.withRequestBodyPart(aMultipart("file").withHeader("Content-Type", containing("text/markdown"))
				.withBody(equalTo("Refunds are paid within 14 days."))
				.build()));
		assertThat(theLastRequest().getBodyAsString()).contains("filename=\"fees.md\"");
	}

	@Test
	void sendsJsonAndFormsFromOneClientWithoutEitherGettingInTheOthersWay() {
		// This client's converters are set by hand, replacing the defaults, so that a secret cannot be
		// handed to a converter nobody chose. Until this task there was exactly one of them and it
		// wrote JSON; a form converter had to be added beside it. Both paths are exercised here, from
		// one client and in one test, because the mistake to guard against is not "multipart does not
		// work" - that would be obvious - but "adding it changed how JSON is written", which would be
		// discovered by every other AI feature at once.
		this.aiService.stubFor(post(urlEqualTo("/v1/classify")).willReturn(okJson("{\"provider\":\"fake\","
				+ "\"models\":{\"chat\":\"c\",\"embedding\":\"e\"},\"embeddingDimensions\":768,"
				+ "\"promptVersions\":{}}")));
		this.aiService.stubFor(post(urlEqualTo(KB_DOCUMENTS)).willReturn(okJson("{\"chunks\":3}")));

		AiMeta classified = this.client.post("/v1/classify", new ClassifyRequest("Printer jammed", 7), AiMeta.class);
		KbIngestResult indexed = this.client.indexDocument(aDocument());
		AiMeta classifiedAgain = this.client.post("/v1/classify", new ClassifyRequest("Printer jammed", 7),
				AiMeta.class);

		assertThat(classified.provider()).isEqualTo("fake");
		assertThat(indexed.chunks()).isEqualTo(3);
		assertThat(classifiedAgain.provider()).isEqualTo("fake");
		this.aiService.verify(2, postRequestedFor(urlEqualTo("/v1/classify"))
			.withHeader("Content-Type", containing("application/json"))
			.withRequestBody(equalToJson("{\"title\":\"Printer jammed\",\"categoryId\":7}")));
	}

	@ParameterizedTest
	@ValueSource(ints = { 413, 422 })
	void keepsTheAiServicesOwnCodeWhenItRefusesADocument(int status) {
		// 422 and 413 mean the service looked at the document and said what is wrong with it, which is
		// the admin's to act on rather than an outage. The code is what the backend turns into the
		// sentence shown beside the document, so losing it would turn every refusal into "try again".
		this.aiService.stubFor(post(urlEqualTo(KB_DOCUMENTS)).willReturn(aResponse().withStatus(status)
			.withHeader("Content-Type", "application/problem+json")
			.withBody("{\"code\":\"DOCUMENT_UNREADABLE\",\"detail\":\"There is no text in this PDF.\"}")));

		AiUnavailableException refused = catchThrowableOfType(AiUnavailableException.class,
				() -> this.client.indexDocument(aDocument()));

		assertThat(refused).hasMessage(AiUnavailableException.REJECTED);
		assertThat(refused.serviceCode()).isEqualTo("DOCUMENT_UNREADABLE");
	}

	@Test
	void hasNoCodeToCarryWhenARefusalCameFromSomethingThatIsNotTheAiService() {
		// A proxy between the two services answers 413 with an HTML page of its own. Reading a code
		// out of that must come out as "no code", not as a second failure while the first is being
		// handled.
		this.aiService.stubFor(post(urlEqualTo(KB_DOCUMENTS)).willReturn(aResponse().withStatus(413)
			.withHeader("Content-Type", "text/html")
			.withBody("<html><body><h1>413 Request Entity Too Large</h1></body></html>")));

		AiUnavailableException refused = catchThrowableOfType(AiUnavailableException.class,
				() -> this.client.indexDocument(aDocument()));

		assertThat(refused).hasMessage(AiUnavailableException.REJECTED);
		assertThat(refused.serviceCode()).isNull();
	}

	@Test
	void asksTheAiServiceToDeleteAChunkSetWithADeleteAndNotAGet() {
		// Only DELETE is routed there. A GET would come back 405, which reads as "the service refused
		// the document" and sends somebody looking at the document instead of at this line.
		this.aiService.stubFor(delete(urlEqualTo("/v1/kb/documents/42")).willReturn(okJson("{\"deleted\":5}")));

		assertThat(this.client.deleteDocumentChunks(42)).isEqualTo(5);

		this.aiService.verify(deleteRequestedFor(urlEqualTo("/v1/kb/documents/42"))
			.withHeader(AiClient.TOKEN_HEADER, equalTo(TOKEN)));
	}

	@Test
	void waitsFarLongerForADocumentThanForAnythingElseBeforeGivingUp() {
		// Indexing embeds every chunk of a document, so the wait is minutes where a classification's
		// is seconds. Both clients sit on one HttpClient; this proves they really do have different
		// waits, which a single shared request factory would silently undo.
		AiProperties properties = new AiProperties(true, this.aiService.baseUrl(), TOKEN,
				new AiProperties.RateLimit(20, Duration.ofMinutes(1)));
		this.aiService.stubFor(post(urlEqualTo(KB_DOCUMENTS))
			.willReturn(okJson("{\"chunks\":1}").withFixedDelay((int) Duration.ofSeconds(1).toMillis())));
		this.aiService.stubFor(post(urlEqualTo("/v1/classify"))
			.willReturn(okJson("{}").withFixedDelay((int) Duration.ofSeconds(1).toMillis())));

		try (AiClient impatientExceptForDocuments = new AiClient(properties, JsonMapper.builder().build(),
				Duration.ofSeconds(2), Duration.ofMillis(200), Duration.ofSeconds(5))) {
			assertThat(impatientExceptForDocuments.indexDocument(aDocument()).chunks()).isEqualTo(1);

			assertThatExceptionOfType(AiUnavailableException.class)
				.isThrownBy(() -> impatientExceptForDocuments.post("/v1/classify", new ClassifyRequest("x", 1),
						AiMeta.class))
				.withMessage(AiUnavailableException.TOO_SLOW);
		}
	}

	private static KbIngestRequest aDocument() {
		return new KbIngestRequest(42, "Fees and refunds", "fees.md", "text/markdown",
				"Refunds are paid within 14 days.".getBytes(StandardCharsets.UTF_8));
	}

	private com.github.tomakehurst.wiremock.verification.LoggedRequest theLastRequest() {
		var requests = this.aiService.findAll(postRequestedFor(urlEqualTo(KB_DOCUMENTS)));
		assertThat(requests).isNotEmpty();
		return requests.get(requests.size() - 1);
	}

	/** A body shaped like the one H-025 will post; only its JSON matters here. */
	private record ClassifyRequest(String title, int categoryId) {
	}

	private static AiClient clientFor(String baseUrl) {
		AiProperties properties = new AiProperties(true, baseUrl, TOKEN,
				new AiProperties.RateLimit(20, Duration.ofMinutes(1)));
		return new AiClient(properties, JsonMapper.builder().build(), Duration.ofSeconds(2), Duration.ofSeconds(2),
				Duration.ofSeconds(2));
	}

	private static com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder okJson(String body) {
		return aResponse().withStatus(200).withHeader("Content-Type", "application/json").withBody(body);
	}

	/** A port that was free a moment ago and has nothing on it now: a connection there is refused. */
	private static int aPortNothingIsListeningOn() {
		try (ServerSocket socket = new ServerSocket(0)) {
			return socket.getLocalPort();
		}
		catch (IOException ex) {
			throw new IllegalStateException("Could not find a free port", ex);
		}
	}

}
