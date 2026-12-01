package io.github.viveksadhu9725.helpdesk.common.error;

/** The request clashes with the current state, for example a duplicate email. Answered with 409. */
public class ConflictException extends ApiException {

	public ConflictException(String message) {
		super(ErrorCode.CONFLICT, message);
	}

}
