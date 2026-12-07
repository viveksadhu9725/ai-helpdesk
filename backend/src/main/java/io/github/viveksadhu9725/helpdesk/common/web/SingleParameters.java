package io.github.viveksadhu9725.helpdesk.common.web;

import java.util.List;
import java.util.stream.Stream;

import io.github.viveksadhu9725.helpdesk.common.error.FieldViolation;
import io.github.viveksadhu9725.helpdesk.common.error.RequestValidationException;
import jakarta.servlet.http.HttpServletRequest;

/**
 * Refuses query parameters that are sent twice although they take one value. Spring would use only
 * the first of two ids and join two texts with a comma, so the list would quietly show something
 * else than was asked for.
 */
public final class SingleParameters {

	static final String REPEATED = "Must be sent only once.";

	private SingleParameters() {
	}

	/** @throws RequestValidationException listing every one of {@code names} that was repeated */
	public static void check(HttpServletRequest request, String... names) {
		List<FieldViolation> errors = Stream.of(names).filter(name -> {
			String[] values = request.getParameterValues(name);
			return values != null && values.length > 1;
		}).map(name -> new FieldViolation(name, REPEATED)).toList();
		if (!errors.isEmpty()) {
			throw new RequestValidationException(errors);
		}
	}

}
