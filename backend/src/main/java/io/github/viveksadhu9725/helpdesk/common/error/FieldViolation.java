package io.github.viveksadhu9725.helpdesk.common.error;

/** One entry of the {@code errors} list in a validation error response. */
public record FieldViolation(String field, String message) {
}
