package io.github.viveksadhu9725.helpdesk.common.security;

import java.io.IOException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.web.servlet.HandlerExceptionResolver;

import io.github.viveksadhu9725.helpdesk.common.error.GlobalExceptionHandler;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Answers authentication (401) and authorization (403) failures from the security filters with
 * the same ProblemDetail JSON as every other error.
 *
 * <p>These failures happen in servlet filters, before any controller runs, so the
 * {@code @RestControllerAdvice} would never see them on its own. This class hands the exception
 * to Spring MVC's exception resolver, which routes it to {@link GlobalExceptionHandler}. The JSON
 * is therefore built in one place only.
 */
public class ProblemDetailSecurityHandler implements AuthenticationEntryPoint, AccessDeniedHandler {

	private static final Logger log = LoggerFactory.getLogger(ProblemDetailSecurityHandler.class);

	private final HandlerExceptionResolver resolver;

	public ProblemDetailSecurityHandler(HandlerExceptionResolver resolver) {
		this.resolver = resolver;
	}

	/**
	 * Adds the {@code WWW-Authenticate} header that RFC 6750 asks for on a 401: plain
	 * {@code Bearer} when no token was sent, {@code error="invalid_token"} when one was sent but
	 * rejected. Written by hand because Spring's bearer entry point also advertises an OAuth
	 * metadata URL that this API does not serve.
	 */
	@Override
	public void commence(HttpServletRequest request, HttpServletResponse response,
			AuthenticationException authException) throws IOException {
		String challenge = authException instanceof InvalidBearerTokenException ? "Bearer error=\"invalid_token\""
				: "Bearer";
		response.setHeader(HttpHeaders.WWW_AUTHENTICATE, challenge);
		resolveOrSendError(request, response, authException, HttpServletResponse.SC_UNAUTHORIZED);
	}

	@Override
	public void handle(HttpServletRequest request, HttpServletResponse response,
			AccessDeniedException accessDeniedException) throws IOException {
		resolveOrSendError(request, response, accessDeniedException, HttpServletResponse.SC_FORBIDDEN);
	}

	/**
	 * The resolver returns null when nothing could handle the exception, for example because
	 * writing the JSON failed. Without a fallback the client would get an empty 200, so the
	 * failure would look like success.
	 */
	private void resolveOrSendError(HttpServletRequest request, HttpServletResponse response, Exception ex,
			int status) throws IOException {
		if (resolver.resolveException(request, response, null, ex) == null && !response.isCommitted()) {
			log.error("Could not write the {} problem response", status, ex);
			response.sendError(status);
		}
	}

}
