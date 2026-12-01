package io.github.viveksadhu9725.helpdesk.common.error;

import java.util.List;

/**
 * Validation that bean validation annotations can't express (for example the password rules)
 * failed. Answered like annotation failures: 400 {@code VALIDATION_FAILED} with an {@code errors} list.
 */
public class RequestValidationException extends ApiException {

	private final List<FieldViolation> errors;

	public RequestValidationException(List<FieldViolation> errors) {
		super(ErrorCode.VALIDATION_FAILED, "Request validation failed.");
		this.errors = List.copyOf(errors);
	}

	public List<FieldViolation> getErrors() {
		return errors;
	}

}
