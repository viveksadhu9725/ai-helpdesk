package io.github.viveksadhu9725.helpdesk.common.error;

/** The caller is known but may not do this. Answered with 403. */
public class ForbiddenException extends ApiException {

	public ForbiddenException(String message) {
		super(ErrorCode.FORBIDDEN, message);
	}

}
