package io.github.viveksadhu9725.helpdesk.common.correlation;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.util.WebUtils;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterChain;

/**
 * The filter on its own, where the things worth checking can be seen directly: what is in the MDC
 * <em>while</em> the request is being handled, and what is left behind afterwards.
 */
class CorrelationIdFilterTest {

	private final CorrelationIdFilter filter = new CorrelationIdFilter();

	@AfterEach
	void clearMdc() {
		MDC.clear();
	}

	@Test
	void aRequestWithoutAnIdGetsOneAndItComesBackOnTheResponse() throws Exception {
		MockHttpServletResponse response = new MockHttpServletResponse();

		filter.doFilter(new MockHttpServletRequest(), response, new MockFilterChain());

		assertThat(response.getHeader(CorrelationId.HEADER)).isNotBlank();
	}

	@Test
	void anIdTheCallerSentIsTheOneUsed() throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest();
		request.addHeader(CorrelationId.HEADER, "order-4711");
		MockHttpServletResponse response = new MockHttpServletResponse();

		filter.doFilter(request, response, new MockFilterChain());

		assertThat(response.getHeader(CorrelationId.HEADER)).isEqualTo("order-4711");
	}

	/**
	 * The value is written into log lines and back out in a header, so a caller must not be able to
	 * put a line break or a header separator in it. A refused value is replaced rather than rejected:
	 * the request is fine, only the caller's own id is not.
	 */
	@Test
	void anIdWithAnythingButLettersDigitsDashesAndUnderscoresIsReplaced() throws Exception {
		for (String hostile : new String[] { "abc\ndef", "abc\n", "abc def", "a:b", "x".repeat(65), "" }) {
			MockHttpServletRequest request = new MockHttpServletRequest();
			request.addHeader(CorrelationId.HEADER, hostile);
			MockHttpServletResponse response = new MockHttpServletResponse();

			filter.doFilter(request, response, new MockFilterChain());

			assertThat(response.getHeader(CorrelationId.HEADER)).isNotEqualTo(hostile).matches("[A-Za-z0-9-]{36}");
		}
	}

	@Test
	void theIdIsInTheMdcWhileTheRequestIsHandledAndGoneAfterwards() throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest();
		request.addHeader(CorrelationId.HEADER, "while-handling");
		String[] seenInside = new String[1];
		FilterChain chain = (req, res) -> seenInside[0] = CorrelationId.current();

		filter.doFilter(request, new MockHttpServletResponse(), chain);

		assertThat(seenInside[0]).isEqualTo("while-handling");
		assertThat(CorrelationId.current()).as("the thread goes back to the pool clean").isNull();
	}

	/**
	 * The container dispatches a second time to render an error, and this filter runs again on that
	 * dispatch. A generated id must survive it: the second run calls {@code setHeader} again, so if it
	 * minted a fresh id that id would overwrite the first, and the caller would be handed one that
	 * appears in none of the log lines of the request that was actually handled.
	 *
	 * <p>The error attribute below is not decoration. {@code OncePerRequestFilter.skipDispatch} only
	 * consults {@code shouldNotFilterErrorDispatch()} when {@code jakarta.servlet.error.request_uri}
	 * is set, so without it this would be an ordinary second request and the override would go
	 * untested - which is exactly what an earlier version of this test did.
	 */
	@Test
	void theErrorDispatchKeepsTheIdTheFirstDispatchGenerated() throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest();
		MockHttpServletResponse first = new MockHttpServletResponse();
		MockHttpServletResponse second = new MockHttpServletResponse();

		filter.doFilter(request, first, new MockFilterChain());
		request.setDispatcherType(DispatcherType.ERROR);
		request.setAttribute(WebUtils.ERROR_REQUEST_URI_ATTRIBUTE, "/error");
		filter.doFilter(request, second, new MockFilterChain());

		assertThat(second.getHeader(CorrelationId.HEADER)).isEqualTo(first.getHeader(CorrelationId.HEADER));
	}

	/** Exactly at the limit is still acceptable; one character past it is the case above. */
	@Test
	void anIdOfExactlySixtyFourCharactersIsAccepted() throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest();
		request.addHeader(CorrelationId.HEADER, "c".repeat(64));
		MockHttpServletResponse response = new MockHttpServletResponse();

		filter.doFilter(request, response, new MockFilterChain());

		assertThat(response.getHeader(CorrelationId.HEADER)).isEqualTo("c".repeat(64));
	}

}
