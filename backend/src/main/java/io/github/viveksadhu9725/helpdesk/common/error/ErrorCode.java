package io.github.viveksadhu9725.helpdesk.common.error;

import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;

/**
 * Machine-readable error codes. Every error response carries one in its {@code code} property,
 * so clients can react to the code instead of parsing the human-readable message.
 */
public enum ErrorCode {

	VALIDATION_FAILED(HttpStatus.BAD_REQUEST),
	/** Any other client error that has no specific code, for example an unsupported HTTP method. */
	BAD_REQUEST(HttpStatus.BAD_REQUEST),
	UNAUTHORIZED(HttpStatus.UNAUTHORIZED),
	FORBIDDEN(HttpStatus.FORBIDDEN),
	NOT_FOUND(HttpStatus.NOT_FOUND),
	CONFLICT(HttpStatus.CONFLICT),
	INVALID_STATUS_TRANSITION(HttpStatus.CONFLICT),
	RATE_LIMITED(HttpStatus.TOO_MANY_REQUESTS),
	/**
	 * An upload bigger than the application accepts. Its own code rather than
	 * {@link #VALIDATION_FAILED}, because the answer is not "a field is wrong" but "send less", and
	 * because the servlet container refuses the body before any field exists to name.
	 */
	UPLOAD_TOO_LARGE(HttpStatus.CONTENT_TOO_LARGE),
	AI_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE),
	INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR);

	private final HttpStatus status;

	ErrorCode(HttpStatus status) {
		this.status = status;
	}

	public HttpStatus status() {
		return status;
	}

	/**
	 * Picks a code for errors raised by Spring itself (unknown URL, wrong method, ...),
	 * which only come with an HTTP status.
	 */
	public static ErrorCode fromStatus(HttpStatusCode status) {
		return switch (status.value()) {
			case 400 -> VALIDATION_FAILED;
			case 401 -> UNAUTHORIZED;
			case 403 -> FORBIDDEN;
			case 404 -> NOT_FOUND;
			case 409 -> CONFLICT;
			case 413 -> UPLOAD_TOO_LARGE;
			case 429 -> RATE_LIMITED;
			default -> status.is5xxServerError() ? INTERNAL_ERROR : BAD_REQUEST;
		};
	}

}
