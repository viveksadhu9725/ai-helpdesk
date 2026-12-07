package io.github.viveksadhu9725.helpdesk.common.error;

import java.math.BigInteger;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import tools.jackson.core.JacksonException;
import tools.jackson.core.exc.InputCoercionException;
import tools.jackson.databind.exc.MismatchedInputException;

/**
 * Turns a value of the wrong kind into a field error: in a JSON body, for example
 * {@code "role": "BOSS"} or {@code "count": "many"}, and in a path or query parameter, for example
 * {@code /sla-policies/CRITICAL}.
 *
 * <p>Jackson reports JSON cases as a {@link MismatchedInputException} (wrong kind of value) or an
 * {@link InputCoercionException} (a number too large for the field), both of which know the path
 * to the field and the Java type it expected. The message is built from the expected type only,
 * never from the rejected value, so nothing the client sent is echoed back.
 */
final class ValueTypeErrors {

	static final String OUT_OF_RANGE = "Is out of range.";

	private static final Pattern WHOLE_NUMBER = Pattern.compile("[+-]?\\d+");

	private ValueTypeErrors() {
	}

	/**
	 * The field error for {@code ex}, or {@code null} when the problem is not a single field (broken
	 * JSON, an empty body, or a body that is not an object at all).
	 */
	static FieldViolation fromJson(Throwable ex) {
		for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
			if (cause instanceof MismatchedInputException mismatch) {
				return violation(mismatch, message(mismatch.getTargetType()));
			}
			if (cause instanceof InputCoercionException tooLarge) {
				return violation(tooLarge, OUT_OF_RANGE);
			}
		}
		return null;
	}

	/**
	 * The message for a path or query parameter that could not be converted to {@code type}.
	 * {@code value} is only inspected, never returned.
	 */
	static String parameterMessage(Class<?> type, Object value, Throwable cause) {
		boolean digitsOnly = value instanceof String text && WHOLE_NUMBER.matcher(text).matches();
		if (type != null && isWholeNumber(type) && digitsOnly && cause instanceof NumberFormatException) {
			return OUT_OF_RANGE;
		}
		return message(type);
	}

	private static FieldViolation violation(JacksonException ex, String message) {
		String field = path(ex.getPath());
		return field.isEmpty() ? null : new FieldViolation(field, message);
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
			// Numbers and booleans are accepted as text, so only an object or a list ends up here.
			return "Must be a single value, not an object or a list.";
		}
		if (type == Instant.class) {
			return "Must be a date and time with a time zone, for example 2026-12-01T00:00:00Z.";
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
