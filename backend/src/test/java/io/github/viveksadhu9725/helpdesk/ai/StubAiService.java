package io.github.viveksadhu9725.helpdesk.ai;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import io.github.viveksadhu9725.helpdesk.common.correlation.CorrelationId;

/**
 * A stand-in for the AI service that the backend can really be pointed at, written on the JDK's own
 * HTTP server rather than on WireMock for one reason: it can be told to <em>stop halfway</em>.
 *
 * <p>That is what makes {@code TicketClassificationFlowTest}'s most important assertion possible
 * without a sleep. While a call is held here, the backend is blocked inside it - it cannot have moved
 * on - so whatever another database connection can see at that moment is exactly what was committed
 * before the call went out. Any test of that ordering written with a delay and a poll would be a test
 * that passes on a fast machine.
 */
final class StubAiService {

	private final HttpServer server;

	private final AtomicInteger calls = new AtomicInteger();

	private final List<String> requests = new CopyOnWriteArrayList<>();

	private final List<String> correlationIds = new CopyOnWriteArrayList<>();

	private final List<String> tokens = new CopyOnWriteArrayList<>();

	/** The paths called, in order, so a test can tell one feature's calls from another's. */
	private final List<String> paths = new CopyOnWriteArrayList<>();

	private final List<String> contentTypes = new CopyOnWriteArrayList<>();

	private volatile String answer = "{}";

	private volatile int status = 200;

	/** Counted down when a call arrives, so a test can act while one is in flight. */
	private volatile CountDownLatch arrived = new CountDownLatch(1);

	/** Open by default; a test closes it to hold a call. */
	private volatile CountDownLatch mayAnswer = new CountDownLatch(0);

	StubAiService() {
		try {
			this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
		this.server.createContext("/", this::handle);
	}

	void start() {
		this.server.start();
	}

	void stop() {
		this.server.stop(0);
	}

	String baseUrl() {
		return "http://127.0.0.1:" + this.server.getAddress().getPort();
	}

	/** Forgets every call and answers this JSON with 200 from now on. */
	void answerWith(String json) {
		reset();
		this.answer = json;
		this.status = 200;
	}

	/**
	 * Forgets every call and answers this status and body from now on, for the failures that are not
	 * the service being down: a document it looked at and refused.
	 */
	void refuseWith(int status, String json) {
		reset();
		this.answer = json;
		this.status = status;
	}

	/** Forgets every call and fails every one from now on, as a service with a problem does. */
	void failEveryCall() {
		reset();
		this.answer = "{\"code\":\"AI_UNAVAILABLE\",\"detail\":\"The model is not available.\"}";
		this.status = 503;
	}

	private void reset() {
		this.calls.set(0);
		this.requests.clear();
		this.correlationIds.clear();
		this.tokens.clear();
		this.paths.clear();
		this.contentTypes.clear();
		this.arrived = new CountDownLatch(1);
		this.mayAnswer = new CountDownLatch(0);
	}

	/** Makes the next call hang until {@link #letItAnswer} is called. */
	void holdTheNextCall() {
		this.mayAnswer = new CountDownLatch(1);
	}

	void letItAnswer() {
		this.mayAnswer.countDown();
	}

	/** Waits until a call is actually in flight here. */
	void awaitACall() throws InterruptedException {
		if (!this.arrived.await(10, TimeUnit.SECONDS)) {
			throw new AssertionError("the backend never called the AI service");
		}
	}

	int calls() {
		return this.calls.get();
	}

	/** The JSON bodies the backend posted, in order. */
	List<String> requests() {
		return List.copyOf(this.requests);
	}

	List<String> correlationIds() {
		return List.copyOf(this.correlationIds);
	}

	List<String> tokens() {
		return List.copyOf(this.tokens);
	}

	List<String> paths() {
		return List.copyOf(this.paths);
	}

	List<String> contentTypes() {
		return List.copyOf(this.contentTypes);
	}

	private void handle(HttpExchange exchange) throws IOException {
		this.calls.incrementAndGet();
		this.requests.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
		this.correlationIds.add(exchange.getRequestHeaders().getFirst(CorrelationId.HEADER));
		this.tokens.add(exchange.getRequestHeaders().getFirst(AiClient.TOKEN_HEADER));
		this.paths.add(exchange.getRequestURI().getPath());
		this.contentTypes.add(exchange.getRequestHeaders().getFirst("Content-Type"));
		this.arrived.countDown();
		try {
			this.mayAnswer.await();
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IOException("interrupted while holding a call", ex);
		}
		byte[] body = this.answer.getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().set("Content-Type", "application/json");
		exchange.sendResponseHeaders(this.status, body.length);
		try (exchange) {
			exchange.getResponseBody().write(body);
		}
	}

}
