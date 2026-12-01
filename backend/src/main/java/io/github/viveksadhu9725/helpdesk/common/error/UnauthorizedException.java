package io.github.viveksadhu9725.helpdesk.common.error;

/** The caller is not (or no longer) authenticated, or the credentials are wrong. Answered with 401. */
public class UnauthorizedException extends ApiException {

	public UnauthorizedException(String message) {
		super(ErrorCode.UNAUTHORIZED, message);
	}

}
