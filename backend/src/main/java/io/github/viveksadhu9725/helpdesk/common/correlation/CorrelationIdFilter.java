package io.github.viveksadhu9725.helpdesk.common.correlation;

import java.io.IOException;

import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Gives every request a correlation id, before anything else runs.
 *
 * <p>{@code HIGHEST_PRECEDENCE} is deliberate: Spring Security's chain sits at {@code -100}, so this
 * filter wraps it, and a request refused with {@code 401} before it reaches any controller still gets
 * an id in its log lines and its answer.
 *
 * <p>The id is written on the response straight away rather than at the end, because a response can
 * be committed by machinery further down that never returns here.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class CorrelationIdFilter extends OncePerRequestFilter {

	/**
	 * Where the chosen id is kept for the rest of the request. The container dispatches a second time
	 * to render an error, and this filter runs again on that dispatch (see below). That second run
	 * calls {@code setHeader} again, so without somewhere to remember the first answer a generated id
	 * would be minted afresh and would overwrite the one already on the response - handing the caller
	 * an id that appears in none of the log lines of the request that was actually handled.
	 *
	 * <p>Not the body: the body of an error dispatch is written by Spring Boot's error controller as a
	 * plain attribute map, and carries no correlation id either way.
	 */
	private static final String ATTRIBUTE = CorrelationIdFilter.class.getName();

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		String correlationId = (String) request.getAttribute(ATTRIBUTE);
		if (correlationId == null) {
			correlationId = CorrelationId.acceptOrGenerate(request.getHeader(CorrelationId.HEADER));
			request.setAttribute(ATTRIBUTE, correlationId);
		}
		MDC.put(CorrelationId.MDC_KEY, correlationId);
		try {
			// Inside the try, so that the key cannot be left on a pooled thread if this throws.
			response.setHeader(CorrelationId.HEADER, correlationId);
			chain.doFilter(request, response);
		}
		finally {
			// The thread goes back to the pool and must not take this request's id with it.
			MDC.remove(CorrelationId.MDC_KEY);
		}
	}

	/**
	 * Run on the error dispatch too, which this filter would otherwise sit out. That dispatch is a
	 * separate trip through the chain, after the first one has already cleared the MDC, so without
	 * this the error page would be the one answer with no id in its log lines.
	 */
	@Override
	protected boolean shouldNotFilterErrorDispatch() {
		return false;
	}

}
