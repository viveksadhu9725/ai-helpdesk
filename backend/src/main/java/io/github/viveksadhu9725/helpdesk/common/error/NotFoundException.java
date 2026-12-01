package io.github.viveksadhu9725.helpdesk.common.error;

/** The requested resource does not exist (or the caller may not know that it exists). Answered with 404. */
public class NotFoundException extends ApiException {

	public NotFoundException(String message) {
		super(ErrorCode.NOT_FOUND, message);
	}

}
