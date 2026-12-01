package io.github.viveksadhu9725.helpdesk.common.error;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.exc.MismatchedInputException;

/**
 * Turns a value of the wrong kind into a field error: in a JSON body, for example
 * {@code "role": "BOSS"} or {@code "count": "many"}, and in a path or query parameter, for example
 * {@code /sla-policies/CRITICAL}.
 *
 * <p>Jackson reports JSON cases as a {@link MismatchedInputException} that knows the path to the
 * field and the Java type it expected. The message is built from the expected type only, never
 * from the rejected value, so nothing the client sent is echoed back.
 */
final class ValueTypeErrors {

	private ValueTypeErrors() {
	}

	/**
	 * The field error for {@code ex}, or {@code null} when the problem is not a single field (broken
	 * JSON, an empty body, or a body that is not an object at all).
	 */
	static FieldViolation fromJson(Throwable ex) {
		MismatchedInputException mismatch = findMismatch(ex);
		if (mismatch == null) {
			return null;
		}
		String field = path(mismatch.getPath());
		if (field.isEmpty()) {
			return null;
		}
		return new FieldViolation(field, message(mismatch.getTargetType()));
	}

	private static MismatchedInputException findMismatch(Throwable ex) {
		for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
			if (cause instanceof MismatchedInputException mismatch) {
				return mismatch;
			}
		}
		return null;
	}

	/** {@code nested.count}, {@code numbers[1]}: the same style as bean validation field names. */
	private static String path(List<JacksonException.Reference> references) {
		StringBuilder path = new StringBuilder();
		for (JacksonException.Reference reference : references) {
			if (reference.getPropertyName() != null) {
				if (!path.isEmpty()) {
					path.append('.');
				}
				path.append(reference.getPropertyName());
			}
			else if (reference.getIndex() >= 0) {
				path.append('[').append(reference.getIndex()).append(']');
			}
		}
		return path.toString();
	}

	/** What a value of {@code type} must look like, for example "Must be a whole number." */
	static String message(Class<?> type) {
		if (type == null) {
			return "Has the wrong type.";
		}
		if (type.isEnum()) {
			String allowed = Arrays.stream(type.getEnumConstants())
				.map(constant -> ((Enum<?>) constant).name())
				.collect(Collectors.joining(", "));
			return "Must be one of: " + allowed + ".";
		}
		if (isWholeNumber(type)) {
			return "Must be a whole number.";
		}
		if (Number.class.isAssignableFrom(type) || type == double.class || type == float.class) {
			return "Must be a number.";
		}
		if (type == Boolean.class || type == boolean.class) {
			return "Must be true or false.";
		}
		if (type == String.class) {
			return "Must be text.";
		}
		if (List.class.isAssignableFrom(type) || type.isArray()) {
			return "Must be a list.";
		}
		return "Has the wrong type.";
	}

	private static boolean isWholeNumber(Class<?> type) {
		return type == Integer.class || type == int.class || type == Long.class || type == long.class
				|| type == Short.class || type == short.class || type == BigInteger.class;
	}

}
