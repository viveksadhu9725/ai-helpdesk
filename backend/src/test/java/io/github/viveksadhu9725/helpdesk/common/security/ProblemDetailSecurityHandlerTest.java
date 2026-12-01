package io.github.viveksadhu9725.helpdesk.common.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.InsufficientAuthenticationException;

/** The fallback when the MVC exception resolver can't write the problem response. */
class ProblemDetailSecurityHandlerTest {

	// A resolver that handles nothing, as when the advice method itself fails.
	private final ProblemDetailSecurityHandler handler = new ProblemDetailSecurityHandler(
			(request, response, handlerObject, ex) -> null);

	@Test
	void unresolvedAuthenticationFailureStillAnswers401() throws Exception {
		var response = new MockHttpServletResponse();

		handler.commence(new MockHttpServletRequest(), response, new InsufficientAuthenticationException("no token"));

		assertThat(response.getStatus()).isEqualTo(401);
		assertThat(response.getHeader("WWW-Authenticate")).isEqualTo("Bearer");
	}

	@Test
	void unresolvedAccessDeniedStillAnswers403() throws Exception {
		var response = new MockHttpServletResponse();

		handler.handle(new MockHttpServletRequest(), response, new AccessDeniedException("no"));

		assertThat(response.getStatus()).isEqualTo(403);
	}

}
