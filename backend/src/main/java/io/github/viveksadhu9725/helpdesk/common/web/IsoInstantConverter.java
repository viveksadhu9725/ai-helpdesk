package io.github.viveksadhu9725.helpdesk.common.web;

import java.time.DateTimeException;
import java.time.Instant;

import org.springframework.core.convert.converter.Converter;
import org.springframework.stereotype.Component;

/**
 * Reads {@link Instant} query parameters: an ISO-8601 date and time with {@code Z} or an offset,
 * and nothing else.
 *
 * <p>Replaces Spring's own conversion, which also accepts a bare number as milliseconds since 1970.
 * {@code createdFrom=2026} would then quietly mean two seconds after midnight on 1 January 1970.
 * Plain dates are refused because a day starts at a different moment in every time zone.
 */
@Component
public class IsoInstantConverter implements Converter<String, Instant> {

	/** Far outside any real use, but within what a PostgreSQL {@code timestamptz} can hold. */
	private static final Instant MIN = Instant.parse("0001-01-01T00:00:00Z");

	private static final Instant END = Instant.parse("+10000-01-01T00:00:00Z");

	/**
	 * @return null for an empty parameter, which counts as left out
	 * @throws IllegalArgumentException for any other format, or a year outside 1 to 9999
	 */
	@Override
	public Instant convert(String source) {
		if (source.isBlank()) {
			return null;
		}
		Instant instant;
		try {
			instant = Instant.parse(source.strip());
		}
		catch (DateTimeException ex) {
			throw new IllegalArgumentException("Not an ISO-8601 instant", ex);
		}
		if (instant.isBefore(MIN) || !instant.isBefore(END)) {
			throw new IllegalArgumentException("Year out of range");
		}
		return instant;
	}

}
