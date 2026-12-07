package io.github.viveksadhu9725.helpdesk.common.error;

/** The request clashes with the current state, for example a duplicate email. Answered with 409. */
public class ConflictException extends ApiException {

	/** For a change based on data that someone else has changed since. */
	public static final String CHANGED_MEANWHILE = "Someone else changed this in the meantime. Load it again and retry.";

	public ConflictException(String message) {
		super(ErrorCode.CONFLICT, message);
	}

}
