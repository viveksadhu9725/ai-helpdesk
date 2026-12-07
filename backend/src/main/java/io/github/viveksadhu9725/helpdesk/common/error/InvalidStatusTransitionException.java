package io.github.viveksadhu9725.helpdesk.common.error;

/** The workflow has no such step, or not for this caller. Answered with 409. */
public class InvalidStatusTransitionException extends ApiException {

	public InvalidStatusTransitionException(String message) {
		super(ErrorCode.INVALID_STATUS_TRANSITION, message);
	}

}
