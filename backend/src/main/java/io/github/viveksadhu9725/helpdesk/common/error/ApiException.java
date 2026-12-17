package io.github.viveksadhu9725.helpdesk.common.error;

import org.springframework.http.HttpStatus;

/**
 * Base class for expected business errors (not found, forbidden, invalid transition, ...).
 *
 * <p>Each feature throws its own subclass, for example a {@code TicketNotFoundException}.
 * {@link GlobalExceptionHandler} turns it into a ProblemDetail response with the status and
 * code from {@link ErrorCode}. The message is shown to the client, so it must never contain
 * internal details.
 */
public abstract class ApiException extends RuntimeException {

	private final ErrorCode code;

	protected ApiException(ErrorCode code, String message) {
		super(message);
		this.code = code;
	}

	/**
	 * @param cause the failure underneath, for whoever catches this. It never reaches the client:
	 * {@link GlobalExceptionHandler} builds the response body from the message and the code alone
	 */
	protected ApiException(ErrorCode code, String message, Throwable cause) {
		super(message, cause);
		this.code = code;
	}

	public ErrorCode getCode() {
		return code;
	}

	public HttpStatus getStatus() {
		return code.status();
	}

}
