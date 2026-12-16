package io.github.viveksadhu9725.helpdesk.common.error;

/** The request clashes with the current state, for example a duplicate email. Answered with 409. */
public class ConflictException extends ApiException {

	/** For a change based on data that someone else has changed since. */
	public static final String CHANGED_MEANWHILE = "Someone else changed this in the meantime. Load it again and retry.";

	/** For a row another transaction is holding, where waiting for it was given up on. */
	public static final String STILL_BUSY = "Someone else is changing this right now. Please try again in a moment.";

	public ConflictException(String message) {
		super(ErrorCode.CONFLICT, message);
	}

}
