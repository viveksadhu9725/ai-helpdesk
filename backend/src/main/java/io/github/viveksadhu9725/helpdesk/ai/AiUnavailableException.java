package io.github.viveksadhu9725.helpdesk.ai;

import io.github.viveksadhu9725.helpdesk.common.error.ApiException;
import io.github.viveksadhu9725.helpdesk.common.error.ErrorCode;

/**
 * The AI service could not answer this request: it is down, it was too slow, it refused the
 * backend, or it sent something the backend could not read.
 *
 * <p>Every one of those comes out of {@link AiClient} as this one exception, and
 * {@code GlobalExceptionHandler} turns it into {@code 503} with {@code "code": "AI_UNAVAILABLE"}.
 * One exception for all of them is deliberate: the caller's options are the same in every case -
 * carry on without the AI, or try again later - and the differences are a matter for the log, where
 * they are written with the cause attached.
 *
 * <p>The message reaches the client, so it says what happened in the plainest terms and never
 * carries the AI service's address, an internal class name or anything from a stack trace. It is
 * built from the fixed texts below, never from another library's message.
 */
public class AiUnavailableException extends ApiException {

	private static final long serialVersionUID = 1L;

	/** Nothing answered at the address at all. */
	static final String UNREACHABLE = "The AI service cannot be reached right now. Please try again shortly.";

	/** It answered, eventually, but not inside the time the backend waits. */
	static final String TOO_SLOW = "The AI service took too long to answer. Please try again shortly.";

	/** It answered with a failure of its own (5xx). */
	static final String FAILED = "The AI service reported a problem. Please try again shortly.";

	/**
	 * It refused or rejected the request (4xx). Deliberately the same text for a wrong internal
	 * token as for any other rejection: which one it was is a matter for whoever can read the log,
	 * not for the person who asked for a suggested reply.
	 */
	static final String REJECTED = "The AI service could not handle this request.";

	/** It answered with something this backend does not understand. */
	static final String UNREADABLE = "The AI service sent an answer this application could not read.";

	/**
	 * The AI service's own short code for this failure, when it sent one, for example
	 * {@code DOCUMENT_UNREADABLE}. Null for everything else - a timeout, an unreachable service, a
	 * failure of its own - because there was no answer to read it from.
	 *
	 * <p>It never reaches the client: the response body is built from {@link #getMessage()} and
	 * {@link ErrorCode#AI_UNAVAILABLE} like any other. It is here for the feature that caught this
	 * and has to decide what to record, which for a knowledge-base document is the difference between
	 * "the AI is not available, this will be tried again" and "there is no text in this file".
	 */
	private final String serviceCode;

	public AiUnavailableException(String message) {
		this(message, null, null);
	}

	/**
	 * @param cause kept for anyone who catches this, and already logged by {@link AiClient}. It
	 * never reaches the response: {@code GlobalExceptionHandler} builds the body from the message
	 * alone
	 */
	public AiUnavailableException(String message, Throwable cause) {
		this(message, null, cause);
	}

	/** @param serviceCode the AI service's own code for the failure, or null if it sent none */
	public AiUnavailableException(String message, String serviceCode, Throwable cause) {
		super(ErrorCode.AI_UNAVAILABLE, message, cause);
		this.serviceCode = serviceCode;
	}

	/** @see #serviceCode */
	public String serviceCode() {
		return this.serviceCode;
	}

}
