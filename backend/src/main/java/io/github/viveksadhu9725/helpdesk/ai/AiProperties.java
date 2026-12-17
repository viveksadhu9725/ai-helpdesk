package io.github.viveksadhu9725.helpdesk.ai;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.util.Locale;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Where the AI service is, what secret opens it, and how much of it one person may use.
 *
 * <p>Bound from {@code helpdesk.ai.*}, which {@code application.yml} fills from {@code AI_ENABLED},
 * {@code AI_SERVICE_URL} and {@code AI_INTERNAL_TOKEN}. With AI switched off the other two may be
 * absent and the application starts normally; with it switched on they are required, and the
 * message names the environment variable rather than the Spring property, because the variable is
 * what somebody has to go and set.
 *
 * <p>The same requirement is also listed in {@link
 * io.github.viveksadhu9725.helpdesk.common.config.RequiredSettings}, which runs before any bean is
 * created and so reports it together with every other missing variable, in the short form the
 * failure analyzer prints. The checks here are what make the requirement true rather than merely
 * reported: they run in every context, a test's included, so no {@link AiClient} can be built
 * half-configured whatever started it.
 *
 * @param enabled whether the backend may call the AI service at all
 * @param serviceUrl its base address, without a trailing slash
 * @param internalToken the secret the AI service checks on every call. Never logged, never in a
 * message, never in {@link #toString()}
 * @param rateLimit how much AI work one user may ask for
 */
@ConfigurationProperties("helpdesk.ai")
public record AiProperties(boolean enabled, String serviceUrl, String internalToken, RateLimit rateLimit) {

	public AiProperties {
		if (rateLimit == null) {
			throw new IllegalArgumentException(
					"helpdesk.ai.rate-limit is not set. It needs max-requests and window; see application.yml.");
		}
		if (enabled) {
			serviceUrl = httpAddress(serviceUrl);
			internalToken = required(internalToken, "AI_INTERNAL_TOKEN",
					"the secret shared with the AI service; it must match INTERNAL_TOKEN there");
		}
	}

	/**
	 * The base address as a {@link URI}, for a client that wants to join paths onto it.
	 *
	 * @throws IllegalStateException if AI is switched off, in which case there is no address
	 */
	public URI serviceUri() {
		if (!enabled) {
			throw new IllegalStateException("AI is switched off (AI_ENABLED), so there is no AI service address.");
		}
		return URI.create(serviceUrl);
	}

	/**
	 * Checks the address and drops any trailing slash, so that every path is joined onto it the same
	 * way and {@code .../v1/meta} can never come out as {@code ...//v1/meta}.
	 *
	 * <p>A bare host and port is the mistake worth catching early: {@code localhost:8000} parses as a
	 * URI whose scheme is {@code localhost}, so without this check it would be accepted at startup
	 * and fail at the first call instead.
	 */
	private static String httpAddress(String serviceUrl) {
		String value = required(serviceUrl, "AI_SERVICE_URL",
				"the base address of the AI service, for example http://localhost:8000");
		URI uri;
		try {
			uri = new URI(value);
		}
		catch (URISyntaxException ex) {
			// The parser's message quotes the offending text, so it is not passed on.
			throw new IllegalArgumentException("AI_SERVICE_URL is not a valid address. It must look like "
					+ "http://localhost:8000 - a scheme, a host and a port, and nothing after them.");
		}
		String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
		if (!("http".equals(scheme) || "https".equals(scheme)) || uri.getHost() == null) {
			throw new IllegalArgumentException("AI_SERVICE_URL must be an absolute http:// or https:// address with a "
					+ "host, for example http://localhost:8000.");
		}
		return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
	}

	/**
	 * A setting counts as set when it holds text that is not blank. Space around it is dropped: these
	 * two come from a {@code .env} file edited by hand, and a trailing space is one keystroke.
	 */
	private static String required(String value, String variable, String whatItIsFor) {
		if (value == null || value.isBlank()) {
			throw new IllegalArgumentException(
					variable + " is not set, but AI_ENABLED is true. Set it to " + whatItIsFor
							+ ", or set AI_ENABLED=false to run without the AI service.");
		}
		return value.strip();
	}

	/** Never prints the token, so the properties can be logged safely. */
	@Override
	public String toString() {
		return "AiProperties[enabled=" + enabled + ", serviceUrl=" + serviceUrl + ", internalToken=****, rateLimit="
				+ rateLimit + "]";
	}

	/**
	 * A fixed window of AI requests per user, from {@code helpdesk.ai.rate-limit.*}.
	 *
	 * @param maxRequests how many AI requests one user may make inside one window
	 * @param window how long that window lasts
	 */
	public record RateLimit(int maxRequests, Duration window) {

		public RateLimit {
			if (maxRequests < 1) {
				throw new IllegalArgumentException(
						"helpdesk.ai.rate-limit.max-requests must be at least 1, but it is " + maxRequests
								+ ". To switch the AI off entirely, set AI_ENABLED=false.");
			}
			if (window == null || window.isNegative() || window.isZero()) {
				throw new IllegalArgumentException(
						"helpdesk.ai.rate-limit.window must be a positive duration, for example 1m.");
			}
		}

	}

}
