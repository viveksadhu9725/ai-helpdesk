package io.github.viveksadhu9725.helpdesk.ai;

/**
 * A feature called the AI service while {@code AI_ENABLED} is false. That is a mistake in the
 * backend's own code, not a problem with the AI service, so it is not an {@link
 * AiUnavailableException}: it is an {@link IllegalStateException}, which {@code
 * GlobalExceptionHandler} logs with its stack trace and answers with a plain {@code 500}.
 *
 * <p>The alternative - answering {@code 503 AI_UNAVAILABLE}, or quietly returning nothing - was
 * rejected on purpose. Both look like a service that is temporarily away, so the bug would sit
 * there behind a message that invites the user to try again, and a feature receiving "nothing"
 * would go on to store it as though the model had answered. A feature must ask {@link
 * AiClient#isEnabled()} first and do its non-AI work; if it does not, this stops it where the
 * mistake is.
 */
public class AiDisabledException extends IllegalStateException {

	private static final long serialVersionUID = 1L;

	AiDisabledException(String path) {
		super("The AI service was called at " + path + " while AI_ENABLED is false. "
				+ "A feature must check AiClient.isEnabled() and work without the AI when it is off.");
	}

}
