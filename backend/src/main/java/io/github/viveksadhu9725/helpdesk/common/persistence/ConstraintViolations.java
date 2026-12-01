package io.github.viveksadhu9725.helpdesk.common.persistence;

import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;

/**
 * Tells which database constraint an insert or update broke. Services use it to turn one expected
 * violation (for example a duplicate email, a race the "exists" check can't prevent) into a clear
 * 409, while every other integrity error stays a logged 500.
 */
public final class ConstraintViolations {

	private ConstraintViolations() {
	}

	/** Whether the exception was caused by the named database constraint. */
	public static boolean violates(DataIntegrityViolationException ex, String constraint) {
		for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
			if (cause instanceof ConstraintViolationException violation) {
				return constraint.equalsIgnoreCase(violation.getConstraintName());
			}
		}
		return false;
	}

}
