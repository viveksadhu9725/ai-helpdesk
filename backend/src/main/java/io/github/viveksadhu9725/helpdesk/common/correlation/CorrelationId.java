package io.github.viveksadhu9725.helpdesk.common.correlation;

import java.util.UUID;
import java.util.regex.Pattern;

import org.slf4j.MDC;

/**
 * The one identifier that ties together everything done because of a single request: every log line
 * it produces, the error body it may answer with, and the background work it starts.
 *
 * <p>The value is kept in SLF4J's {@link MDC}, which is a map attached to the current thread. That is
 * what lets a log line carry it without every call passing it along, and it is also why work handed
 * to another thread needs {@link MdcTaskDecorator} to carry it across.
 */
public final class CorrelationId {

	/** Read from the request if it is there, and always written back on the response. */
	public static final String HEADER = "X-Correlation-Id";

	/** Also the name used in {@code logging.pattern.correlation}, so the two must stay in step. */
	public static final String MDC_KEY = "correlationId";

	/**
	 * What an inbound value is allowed to look like. This is not fussiness: the value goes into log
	 * lines and back out in a response header, so a caller who could put a newline in it could forge
	 * log entries or split the response headers. Anything that does not match is thrown away and a
	 * fresh id is generated instead, which costs the caller nothing but their own tracing.
	 */
	private static final Pattern ACCEPTABLE = Pattern.compile("[A-Za-z0-9_-]{1,64}");

	private CorrelationId() {
	}

	/** The id of the request being handled on this thread, or {@code null} outside one. */
	public static String current() {
		return MDC.get(MDC_KEY);
	}

	static String acceptOrGenerate(String inbound) {
		return inbound != null && ACCEPTABLE.matcher(inbound).matches() ? inbound : UUID.randomUUID().toString();
	}

}
