package io.github.viveksadhu9725.helpdesk.ai;

import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.converter.ResourceHttpMessageConverter;
import org.springframework.http.converter.StringHttpMessageConverter;
import org.springframework.http.converter.multipart.MultipartHttpMessageConverter;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import io.github.viveksadhu9725.helpdesk.ai.dto.AiMeta;
import io.github.viveksadhu9725.helpdesk.ai.dto.ClassifyRequest;
import io.github.viveksadhu9725.helpdesk.ai.dto.ClassifyResult;
import io.github.viveksadhu9725.helpdesk.ai.dto.KbIngestRequest;
import io.github.viveksadhu9725.helpdesk.ai.dto.KbIngestResult;
import io.github.viveksadhu9725.helpdesk.common.correlation.CorrelationId;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The one way the backend talks to the AI service.
 *
 * <p>Three things are true of every call made through here, which is the reason it exists at all
 * rather than each feature holding its own client:
 *
 * <ul>
 * <li>It carries the shared secret in {@code X-Internal-Token} and the correlation id of the
 * request that caused it, so the AI service's log lines for this work can be found with the same
 * one word as the backend's.</li>
 * <li>It gives up after {@link #READ_TIMEOUT}, so no request can hold a thread for ever.</li>
 * <li>Every way it can fail comes out as one {@link AiUnavailableException}, which the one
 * {@code @RestControllerAdvice} turns into {@code 503 AI_UNAVAILABLE}. Nothing a library said
 * reaches the caller.</li>
 * </ul>
 *
 * <p>Nothing sent to the AI service is logged. A request body is a ticket - somebody's name, their
 * problem, sometimes an invoice number - and a client that logged what it posted would copy all of
 * it into the log of a service that has no business keeping it. What is logged is the path, the
 * kind of failure and the correlation id. The token is never logged anywhere, in any form.
 */
@Component
public class AiClient implements AutoCloseable {

	/** The header the AI service checks on every route under {@code /v1}. */
	public static final String TOKEN_HEADER = "X-Internal-Token";

	/**
	 * How long the backend waits for an answer, and deliberately longer than the AI service's own
	 * deadlines: it gives up on a generation after 20 seconds and on an embedding after 10.
	 *
	 * <p>The order matters. The service that is actually doing the work is the one that knows what
	 * went wrong, and when it gives up it answers {@code 503} with a code, writes a row to
	 * {@code ai.llm_calls} saying which model timed out, and leaves nothing half-done. If the
	 * backend gave up first, all of that would be lost: the backend would see a dead socket and
	 * guess, and the AI service would carry on talking to the model for an answer nobody is waiting
	 * for. Five seconds of headroom is enough for the service to notice, record and answer.
	 *
	 * <p>So this number is not a setting. A deployment that could lower it to 15 seconds would be
	 * able to break that ordering by accident, and the symptom - occasional timeouts that no row in
	 * {@code ai.llm_calls} explains - is a miserable thing to debug.
	 */
	static final Duration READ_TIMEOUT = Duration.ofSeconds(25);

	/**
	 * How long to wait for the connection itself. Short on purpose, because it is a different
	 * question: an address nothing is listening on is a mistake in the configuration or a service
	 * that is down, and neither gets better by waiting 25 seconds for it.
	 */
	static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);

	/**
	 * How long the backend waits for a knowledge-base document to be indexed, which is a different
	 * kind of work from everything else here and needs a number of its own.
	 *
	 * <p>Indexing one document is not one answer about one ticket: it is the text pulled out of a
	 * file, cut into as many as 250 chunks, and embedded in batches - eight calls to a provider in
	 * the worst case, each allowed ten seconds. The AI service gives up after 105 seconds
	 * (its own {@code INGEST_TIMEOUT_SECONDS}, calculated from those caps rather than written down),
	 * and this waits five seconds longer for the same reason {@link #READ_TIMEOUT} waits five seconds
	 * longer than a generation: the service doing the work is the one that knows what went wrong, so
	 * it has to be the one that gives up first.
	 *
	 * <p>Nobody is waiting on this. The document is stored and committed as {@code PENDING} before the
	 * call is made, and the call runs on {@code AiConfig.KB_EXECUTOR}. The only thing the long wait
	 * costs is one of those threads - which is exactly why this number is separate from
	 * {@link #READ_TIMEOUT} and named so that nobody reuses it for a request somebody is waiting for.
	 */
	static final Duration KB_INGEST_READ_TIMEOUT = Duration.ofSeconds(110);

	/**
	 * HTTP/1.1, pinned, rather than the JDK client's default of HTTP/2.
	 *
	 * <p>Over a plain {@code http://} address the JDK client does not simply speak HTTP/2: it sends
	 * the first request as HTTP/1.1 asking to be upgraded to h2c, and an upgrade request is not
	 * allowed to carry a body. Against a server that accepts the upgrade - which the test's stub
	 * service does, and so does many a proxy - the first POST is answered with the stream being
	 * cancelled, and the backend sees a transport failure it can tell nothing useful about. Every AI
	 * feature from classification onwards is a POST, so this is not a corner.
	 *
	 * <p>There is nothing to miss. The AI service is uvicorn, which speaks only HTTP/1.1 anyway; the
	 * hop is a short internal one; and HTTP/2's multiplexing buys nothing for a handful of
	 * sequential calls, while the upgrade negotiation costs a round trip on every new connection.
	 */
	static final HttpClient.Version HTTP_VERSION = HttpClient.Version.HTTP_1_1;

	/** How far down a chain of causes to look for a timeout before giving up on the question. */
	private static final int MAX_CAUSE_DEPTH = 20;

	private static final Logger log = LoggerFactory.getLogger(AiClient.class);

	private final AiProperties properties;

	/** Kept so a refusal's short {@code code} can be read out of its body; see {@link #serviceCodeOf}. */
	private final JsonMapper jsonMapper;

	/** Null when the AI is switched off, which is what makes "no call is attempted" a fact. */
	private final RestClient restClient;

	/**
	 * The same client with {@link #KB_INGEST_READ_TIMEOUT} instead of {@link #READ_TIMEOUT}, for the
	 * one path that needs it. A second client rather than a per-request setting because the read
	 * timeout belongs to the request factory, and two factories over one {@link HttpClient} is
	 * cheaper and clearer than rebuilding one per call. Null when the AI is switched off.
	 */
	private final RestClient ingestClient;

	/** Kept so the selector thread behind it can be closed with the application. */
	private final HttpClient httpClient;

	/**
	 * {@code @Autowired} because there are two constructors, and with two Spring will not guess: the
	 * other one exists only for the tests.
	 */
	@Autowired
	public AiClient(AiProperties properties, JsonMapper jsonMapper) {
		this(properties, jsonMapper, CONNECT_TIMEOUT, READ_TIMEOUT, KB_INGEST_READ_TIMEOUT);
	}

	/**
	 * The same client with the two waits shortened, for the tests that prove what it does when the
	 * clock runs out. A test that waited the real 25 seconds to see a timeout is a test nobody runs;
	 * that the real numbers are the right ones is asked separately, of the constants themselves.
	 */
	AiClient(AiProperties properties, JsonMapper jsonMapper, Duration connectTimeout, Duration readTimeout,
			Duration ingestReadTimeout) {
		this.properties = properties;
		this.jsonMapper = jsonMapper;
		if (properties.enabled()) {
			this.httpClient = HttpClient.newBuilder()
				.version(HTTP_VERSION)
				.connectTimeout(connectTimeout)
				.build();
			this.restClient = buildRestClient(properties, jsonMapper, requestFactory(this.httpClient, readTimeout));
			this.ingestClient = buildRestClient(properties, jsonMapper,
					requestFactory(this.httpClient, ingestReadTimeout));
			log.info("The AI service is switched on at {}", properties.serviceUrl());
		}
		else {
			this.httpClient = null;
			this.restClient = null;
			this.ingestClient = null;
			log.info("The AI service is switched off (AI_ENABLED), so no AI feature will call it");
		}
	}

	/**
	 * Whether the AI service may be called at all. A feature asks this first and does its non-AI
	 * work when the answer is false; calling anyway throws {@link AiDisabledException}.
	 */
	public boolean isEnabled() {
		return this.properties.enabled();
	}

	/**
	 * What the AI service is running with: its provider, its models and its prompt versions.
	 *
	 * @throws AiUnavailableException if the service does not answer, refuses, fails, or answers
	 * with something that cannot be read
	 * @throws AiDisabledException if the AI is switched off
	 */
	public AiMeta meta() {
		return get("/v1/meta", AiMeta.class);
	}

	/**
	 * Which category and priority a ticket belongs to.
	 *
	 * <p>The answer is already checked on the AI service's side and checked again by
	 * {@link ClassifyResult}, so what comes back here is either usable or an exception.
	 *
	 * @throws AiUnavailableException if the service does not answer, refuses, fails, or answers with
	 * something that cannot be read - including an answer that breaks {@link ClassifyResult}'s rules
	 * @throws AiDisabledException if the AI is switched off
	 */
	public ClassifyResult classify(ClassifyRequest request) {
		return post("/v1/classify", request, ClassifyResult.class);
	}

	/**
	 * Has one knowledge-base document read, chunked, embedded and stored, and answers with how many
	 * chunks it became.
	 *
	 * <p>The one call in this client that sends a file rather than JSON, and the one that waits
	 * {@link #KB_INGEST_READ_TIMEOUT} rather than {@link #READ_TIMEOUT}. Calling it on a request
	 * thread would be a mistake; it belongs on {@code AiConfig.KB_EXECUTOR}, where nobody is waiting.
	 *
	 * <p>It is safe to call again for the same document: the AI service replaces that document's
	 * chunks in one transaction, so a second call either replaces them or leaves the previous ones.
	 *
	 * @throws AiUnavailableException if the service does not answer, fails, or refuses the document.
	 * A refusal carries the AI service's own code - see {@link AiUnavailableException#serviceCode()} -
	 * because "there is no text in this PDF" and "there is too much of it" are different things to
	 * tell the admin who uploaded it
	 * @throws AiDisabledException if the AI is switched off
	 */
	public KbIngestResult indexDocument(KbIngestRequest request) {
		String path = "/v1/kb/documents";
		return exchange(path, () -> ingest(path).post()
			.uri(path)
			.contentType(MediaType.MULTIPART_FORM_DATA)
			.body(multipartOf(request))
			.retrieve()
			.body(KbIngestResult.class));
	}

	/**
	 * Removes one document's chunks from the AI service's schema.
	 *
	 * <p>Not called when a document is deleted: the foreign key from {@code ai.kb_chunks} to
	 * {@code kb_documents} cascades, so by the time the delete has committed the chunks are already
	 * gone, and calling this as well would be a second thing doing the same job. It is here because
	 * the AI service offers it and a future repair - a document whose chunks should go while the
	 * document stays - has somewhere to go.
	 *
	 * @throws AiUnavailableException if the service does not answer, refuses or fails
	 * @throws AiDisabledException if the AI is switched off
	 */
	public int deleteDocumentChunks(long documentId) {
		String path = "/v1/kb/documents/" + documentId;
		return delete(path, DeletedChunks.class).deleted();
	}

	/** What {@code DELETE /v1/kb/documents/\{id\}} answers. */
	record DeletedChunks(int deleted) {
	}

	/**
	 * One GET, with every failure turned into {@link AiUnavailableException}.
	 *
	 * <p>Package-private rather than public: the features that come next add a method of their own
	 * beside {@link #meta()} and go through here, so the rules above stay in one place and a new
	 * feature cannot forget one of them.
	 */
	<T> T get(String path, Class<T> type) {
		return exchange(path, () -> client(path).get().uri(path).retrieve().body(type));
	}

	/** One DELETE, with every failure turned into {@link AiUnavailableException}. */
	<T> T delete(String path, Class<T> type) {
		return exchange(path, () -> client(path).delete().uri(path).retrieve().body(type));
	}

	/** One POST of a JSON body. The body itself is never logged; see the class comment. */
	<T> T post(String path, Object body, Class<T> type) {
		return exchange(path,
				() -> client(path).post().uri(path).contentType(MediaType.APPLICATION_JSON).body(body).retrieve().body(type));
	}

	/**
	 * Runs one call and translates whatever comes out of it.
	 *
	 * <p>The order of the catch blocks is the order of the class hierarchy: both
	 * {@link RestClientResponseException} (the service answered, with a status the backend does not
	 * accept) and {@link ResourceAccessException} (nothing to read) are kinds of
	 * {@link RestClientException}, which is the last resort and is where a body that does not parse
	 * arrives.
	 */
	private <T> T exchange(String path, Call<T> call) {
		try {
			T body = call.run();
			if (body == null) {
				// A 200 with no body at all. Nothing further up can do anything sensible with null,
				// and a feature that stored it would store "the model said nothing" as an answer.
				log.warn("The AI service answered {} with an empty body", path);
				throw new AiUnavailableException(AiUnavailableException.UNREADABLE);
			}
			return body;
		}
		catch (RestClientResponseException ex) {
			throw answeredWithAFailure(path, ex);
		}
		catch (ResourceAccessException ex) {
			// The JDK's client reports both a connection that was never made and an answer that
			// never finished as an I/O failure; only the cause tells them apart, and the difference
			// is worth keeping because one is "it is down" and the other "it is slow".
			boolean timedOut = isReadTimeout(ex);
			log.warn("The AI service at {} {} ({})", path, timedOut ? "did not answer in time" : "could not be reached",
					ex.getMostSpecificCause().toString());
			log.debug("Where the call to the AI service failed", ex);
			throw new AiUnavailableException(
					timedOut ? AiUnavailableException.TOO_SLOW : AiUnavailableException.UNREACHABLE, ex);
		}
		catch (RestClientException ex) {
			// The answer arrived and could not be turned into the expected type: not JSON at all,
			// JSON of another shape, or a content type no converter here handles.
			log.warn("The AI service answered {} with something this backend could not read: {}", path,
					ex.getMostSpecificCause().toString());
			log.debug("Where the answer from the AI service could not be read", ex);
			throw new AiUnavailableException(AiUnavailableException.UNREADABLE, ex);
		}
	}

	/**
	 * A status the backend does not accept. The body is not logged whole - the AI service's error
	 * bodies are short, but an answer meant for a person is not something to paste into a log line.
	 */
	private AiUnavailableException answeredWithAFailure(String path, RestClientResponseException ex) {
		int status = ex.getStatusCode().value();
		if (status == 422 || status == 413) {
			// The AI service looked at what it was sent and said what is wrong with it: a PDF with no
			// text in it, a file too big, a format it does not read. That is not a failure of the
			// service, and the difference is worth carrying: it is what an admin is told about their
			// own document. The sentence is not taken from the body - a message built from another
			// service's text is a message nobody here controls - only the short code.
			String code = serviceCodeOf(ex);
			log.info("The AI service refused a document sent to {} ({} {})", path, status, code);
			return new AiUnavailableException(AiUnavailableException.REJECTED, code, ex);
		}
		if (status == 401 || status == 403) {
			// The failure with a single likely cause, so the log says what to go and check first.
			// It suggests rather than asserts: the AI service answers 401 when the secret is wrong,
			// but a 403 could as easily come from a proxy or a network policy between the two, and a
			// log that says flatly "the token is wrong" sends somebody to rotate a correct secret.
			// Neither value is printed: it is the comparison that failed, and printing either half
			// of it would put a secret in the log.
			log.error("The AI service refused this backend ({} at {}). First check that AI_INTERNAL_TOKEN here "
					+ "and INTERNAL_TOKEN on the AI service hold the same value; a 403 can also come from "
					+ "something between the two services.", status, path);
			return new AiUnavailableException(AiUnavailableException.REJECTED, ex);
		}
		if (ex.getStatusCode().is5xxServerError()) {
			log.warn("The AI service failed on {} with status {}", path, status);
			log.debug("The failure the AI service reported", ex);
			return new AiUnavailableException(AiUnavailableException.FAILED, ex);
		}
		log.warn("The AI service rejected {} with status {}", path, status);
		log.debug("The rejection the AI service reported", ex);
		return new AiUnavailableException(AiUnavailableException.REJECTED, ex);
	}

	private RestClient client(String path) {
		if (this.restClient == null) {
			throw new AiDisabledException(path);
		}
		return this.restClient;
	}

	/**
	 * The {@code code} out of the AI service's error body, or null.
	 *
	 * <p>Read from the raw text rather than through a converter: this runs while an exception is
	 * already being handled, and a body that is not the expected JSON - a proxy's HTML error page,
	 * say - must come out as "no code" rather than as a second failure on top of the first.
	 */
	private String serviceCodeOf(RestClientResponseException ex) {
		try {
			JsonNode code = this.jsonMapper.readTree(ex.getResponseBodyAsString()).get("code");
			return code != null && code.isString() ? code.asString() : null;
		}
		catch (RuntimeException parseFailure) {
			log.debug("The AI service's error body carried no readable code", parseFailure);
			return null;
		}
	}

	private RestClient ingest(String path) {
		if (this.ingestClient == null) {
			throw new AiDisabledException(path);
		}
		return this.ingestClient;
	}

	/**
	 * One document as the three parts the AI service's form takes.
	 *
	 * <p>Built as a plain map and not with Spring's {@code MultipartBodyBuilder}, which would be the
	 * obvious choice and does not work here: that class has methods taking a reactive
	 * {@code Publisher}, so loading it needs {@code org.reactivestreams} on the classpath, and this
	 * backend has no reactive stack. The first call would fail with a {@code NoClassDefFoundError}
	 * rather than anything that reads as a missing dependency.
	 *
	 * <p>The file part needs two things the other two do not: a name, which
	 * {@code FormHttpMessageConverter} takes from the resource's own {@code getFilename()}, and a
	 * content type, which is how the AI service knows whether to read it with pypdf or as text.
	 */
	private static MultiValueMap<String, Object> multipartOf(KbIngestRequest request) {
		HttpHeaders fileHeaders = new HttpHeaders();
		fileHeaders.setContentType(MediaType.parseMediaType(request.contentType()));
		MultiValueMap<String, Object> parts = new LinkedMultiValueMap<>();
		parts.add("documentId", String.valueOf(request.documentId()));
		parts.add("title", request.title());
		parts.add("file", new HttpEntity<>(new UploadedFile(request.content(), request.filename()), fileHeaders));
		return parts;
	}

	/**
	 * The document's bytes with the name it was uploaded under.
	 *
	 * <p>{@code FormHttpMessageConverter} writes a part's {@code filename} from the resource, so a
	 * plain {@code ByteArrayResource} - whose name is null - would send the file nameless and the AI
	 * service would see a form field rather than a file.
	 */
	private static final class UploadedFile extends ByteArrayResource {

		private final String filename;

		private UploadedFile(byte[] content, String filename) {
			super(content);
			this.filename = filename;
		}

		@Override
		public String getFilename() {
			return this.filename;
		}

	}

	/**
	 * Whether an I/O failure was an answer that never finished, rather than a connection that was
	 * never made. The two deserve different words: one is a service that is working too slowly, the
	 * other is a service that is not there, and only the second is worth looking at the address for.
	 *
	 * <p>A connect timeout counts as the second even though its name says timeout - nothing accepted
	 * the connection, which is what a firewall swallowing the packets looks like. The class name is
	 * matched rather than the type, so swapping the HTTP client underneath cannot silently stop a
	 * timeout being recognised as one.
	 */
	private static boolean isReadTimeout(ResourceAccessException ex) {
		// Bounded rather than "until the cause is null": a chain that loops back on itself would
		// otherwise spin for ever on a request thread. No client here builds one, and the bound
		// costs a counter, which is cheaper than being sure of that again later.
		Throwable cause = ex;
		for (int depth = 0; cause != null && depth < MAX_CAUSE_DEPTH; depth++, cause = cause.getCause()) {
			String name = cause.getClass().getSimpleName();
			if (name.contains("ConnectTimeout")) {
				return false;
			}
			if (name.contains("Timeout")) {
				return true;
			}
		}
		return false;
	}

	private static ClientHttpRequestFactory requestFactory(HttpClient httpClient, Duration readTimeout) {
		JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
		factory.setReadTimeout(readTimeout);
		return factory;
	}

	/**
	 * The secret and the correlation id are added by a request initializer rather than by each
	 * method, so a call that forgets them is a call that cannot be written. The correlation id has
	 * to be read here, when the request is made, and not when this client is built: it is different
	 * for every request, and it is read from the MDC of the thread making the call. Background work
	 * carries it across through {@code MdcTaskDecorator}.
	 *
	 * <p>The message converter is the application's own {@code JsonMapper}, so an answer from the
	 * AI service is read under exactly the rules the backend's own API is read under, rather than
	 * under a second set of Jackson defaults nobody configured. The two here replace the defaults
	 * rather than adding to them: this client speaks JSON and, on one path, multipart, and an answer
	 * in anything else is an answer it should refuse rather than half-understand.
	 *
	 * <p>The second one is the file upload the comment here used to predict.
	 * {@link MultipartHttpMessageConverter} only ever claims {@code multipart/form-data}, so it
	 * cannot read or write anything the JSON converter was handling: every other path behaves exactly
	 * as it did, which {@code AiClientTest} checks in the same class as the upload.
	 *
	 * <p>It is given its two part converters by hand rather than taking its defaults, for the same
	 * reason the client's own converters are set by hand: a string and a resource are all this form
	 * is made of, and no part of it is JSON. {@code FormHttpMessageConverter} is <em>not</em> the one
	 * to use - it looks like it, and up to Spring Framework 7.0 it was. Since 7.1 it writes URL
	 * encoded forms only, and multipart is this converter's job.
	 */
	private static RestClient buildRestClient(AiProperties properties, JsonMapper jsonMapper,
			ClientHttpRequestFactory requestFactory) {
		String token = properties.internalToken();
		return RestClient.builder()
			.baseUrl(properties.serviceUrl())
			.requestFactory(requestFactory)
			.messageConverters(List.of(new JacksonJsonHttpMessageConverter(jsonMapper),
					new MultipartHttpMessageConverter(
							List.of(new StringHttpMessageConverter(StandardCharsets.UTF_8),
									new ResourceHttpMessageConverter()))))
			.requestInitializer(request -> {
				request.getHeaders().set(TOKEN_HEADER, token);
				String correlationId = CorrelationId.current();
				if (correlationId != null) {
					request.getHeaders().set(CorrelationId.HEADER, correlationId);
				}
			})
			.build();
	}

	/**
	 * Closes the HTTP client with the application context, so its selector thread goes with it.
	 * Spring calls this itself, because the bean is {@link AutoCloseable}.
	 *
	 * <p>{@code shutdownNow} rather than {@code close}: {@code close} waits for every request still
	 * in flight, and this client waits up to 25 seconds for one. A stop that arrives while the
	 * startup announcer is still waiting on an AI service that accepted the connection and then went
	 * quiet would hold the whole shutdown for the rest of that time - which is the entire budget in
	 * {@code spring.lifecycle.timeout-per-shutdown-phase}. Nothing in flight here is worth waiting
	 * for: a request a caller has given up on cannot be delivered anywhere.
	 */
	@Override
	public void close() {
		if (this.httpClient != null) {
			this.httpClient.shutdownNow();
		}
	}

	/** One call, so that {@link #exchange} can wrap any of them without repeating the catch blocks. */
	@FunctionalInterface
	private interface Call<T> {

		T run();

	}

}
