package io.github.viveksadhu9725.helpdesk.common.error;

import java.time.Duration;

/**
 * Too many requests in a short time. Answered with 429 and a {@code Retry-After} header that tells
 * the client how many seconds to wait.
 */
public class RateLimitedException extends ApiException {

	private final Duration retryAfter;

	public RateLimitedException(String message, Duration retryAfter) {
		super(ErrorCode.RATE_LIMITED, message);
		this.retryAfter = retryAfter;
	}

	/** Whole seconds, rounded up and at least 1, as the {@code Retry-After} header needs. */
	public long retryAfterSeconds() {
		long seconds = retryAfter.toSeconds() + (retryAfter.toNanosPart() > 0 ? 1 : 0);
		return Math.max(1, seconds);
	}

}
