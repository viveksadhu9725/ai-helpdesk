package io.github.viveksadhu9725.helpdesk.diagnostics;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.swagger.v3.oas.annotations.Hidden;
import jakarta.servlet.http.HttpServletRequest;

/**
 * <strong>Temporary.</strong> Reports what this server sees of the caller's own request: the
 * address the servlet container resolved, and the forwarding headers that arrived with it.
 *
 * <p>Why it exists. The login rate limit counts failed attempts per client address, taken from
 * {@code HttpServletRequest.getRemoteAddr()}. On the hosted demo that address does not behave the
 * way the application needs, and four rounds of trying to fix it all reasoned backwards from the
 * rate limiter's behaviour to what the proxy must be sending. Each of those inferences turned out
 * to have an explanation nobody had listed. Nothing the application serves reports a header it
 * received, so the contents of {@code X-Forwarded-For} on the deployment have never once been read.
 * This endpoint reads them.
 *
 * <p>Why it is safe to run on a public demo, and the tests that hold it to that:
 * <ul>
 * <li>It needs an agent's or admin's access token ({@code SecurityConfig}); anonymous callers get a
 * 401 and customers a 403. A token on its own would not be much of a gate here, because sign-up is
 * public and has no rate limit of its own, so anyone can hold a customer token a second later. The
 * role rule does not make the endpoint secret either - the demo agent's password is published in
 * the README - it keeps it off accounts a stranger created for themselves.</li>
 * <li>It answers only about the request that asked. There is no way to ask it about anybody else,
 * so a caller learns nothing they could not have learnt by looking at their own network traffic -
 * except what the proxy in front adds, which is the point.</li>
 * <li>{@code @Hidden} keeps it out of {@code /v3/api-docs}, so it does not appear in Swagger UI and
 * is not part of the published API.</li>
 * </ul>
 *
 * <p>Only the forwarding headers below have their values returned. Every header name is listed, so
 * that a platform header nobody thought of can still be noticed, but returning all the values would
 * hand the caller their own {@code Authorization} header back and widen this from "what the proxy
 * added" to "everything about my request".
 *
 * <p>This class goes away with the decision it was written to settle; it is not part of the API.
 */
@Hidden
@RestController
@RequestMapping("/api/v1/diagnostics")
class RequestOriginController {

	/**
	 * The headers worth a value, lowercased for matching. The {@code X-Forwarded-*} family is what
	 * a servlet container reads; the {@code CF-*} ones are Cloudflare's, which the platform's
	 * responses say is in front of this service; the rest are the names other networks use for the
	 * same thing, and are here because the point of the probe is to find the one that is present.
	 */
	static final List<String> FORWARDING_HEADERS = List.of("X-Forwarded-For", "X-Forwarded-Proto",
			"X-Forwarded-Host", "X-Forwarded-Port", "X-Forwarded-Prefix", "X-Forwarded-Server", "Forwarded", "Via",
			"CF-Connecting-IP", "CF-Connecting-IPv6", "CF-IPCountry", "CF-RAY", "CF-Visitor", "CF-Worker",
			"True-Client-IP", "X-Real-IP", "X-Client-IP", "X-Cluster-Client-IP", "Fastly-Client-IP", "Fly-Client-IP",
			"X-Original-Forwarded-For", "X-Request-Start", "X-Render-Origin-Server");

	private static final Logger log = LoggerFactory.getLogger(RequestOriginController.class);

	/**
	 * What the server made of the caller's own request.
	 *
	 * @param remoteAddr what {@code getRemoteAddr()} returns, which is the rate limiter's key
	 * @param remoteHost what {@code getRemoteHost()} returns
	 * @param remotePort the port of the peer connection
	 * @param localAddr the address inside the container the connection arrived on
	 * @param scheme {@code http} or {@code https} as the server believes it
	 * @param secure whether the server considers the connection secure
	 * @param forwardingHeaders the values of {@link #FORWARDING_HEADERS} that arrived, in the order
	 * they arrived, and only those that did
	 * @param headerNames the name of every header of the request, lowercased, values left out
	 */
	record RequestOrigin(String remoteAddr, String remoteHost, int remotePort, String localAddr, String scheme,
			boolean secure, Map<String, List<String>> forwardingHeaders, List<String> headerNames) {
	}

	@GetMapping("/request-origin")
	RequestOrigin requestOrigin(HttpServletRequest request) {
		Map<String, List<String>> forwarding = new LinkedHashMap<>();
		for (String name : FORWARDING_HEADERS) {
			List<String> values = Collections.list(request.getHeaders(name));
			if (!values.isEmpty()) {
				forwarding.put(name, values);
			}
		}
		List<String> names = new ArrayList<>();
		for (String name : Collections.list(request.getHeaderNames())) {
			names.add(name.toLowerCase(Locale.ROOT));
		}
		Collections.sort(names);
		// One line in the log as well as the answer: the log is the record that survives the
		// request, and on a platform whose logs are not readable from here the answer is the
		// only copy that reaches anybody.
		log.info("Request origin: remoteAddr={} remoteHost={} remotePort={} localAddr={} scheme={} secure={} "
				+ "forwarding={} headers={}", request.getRemoteAddr(), request.getRemoteHost(),
				request.getRemotePort(), request.getLocalAddr(), request.getScheme(), request.isSecure(), forwarding,
				names);
		return new RequestOrigin(request.getRemoteAddr(), request.getRemoteHost(), request.getRemotePort(),
				request.getLocalAddr(), request.getScheme(), request.isSecure(), forwarding, names);
	}

}
