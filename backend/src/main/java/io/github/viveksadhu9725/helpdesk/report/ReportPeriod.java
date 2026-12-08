package io.github.viveksadhu9725.helpdesk.report;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import io.github.viveksadhu9725.helpdesk.common.error.FieldViolation;
import io.github.viveksadhu9725.helpdesk.common.error.RequestValidationException;

/** What a report covers. The start belongs to it, the end doesn't, as with the filters of the ticket list. */
record ReportPeriod(Instant from, Instant to) {

	static final int DEFAULT_DAYS = 30;

	/** A whole year, leap years included. */
	static final int MAX_DAYS = 366;

	/**
	 * @param from null for {@value #DEFAULT_DAYS} UTC days, the one {@code to} lies in included
	 * @param to null for now
	 * @throws RequestValidationException if it ends before it starts, or is too long
	 */
	static ReportPeriod of(Instant from, Instant to, Instant now) {
		Instant end = to == null ? now : to;
		Instant start = from == null ? defaultStart(end) : from;
		if (start.isAfter(end)) {
			throw refuse(to == null ? "Must not be in the future when to is left out." : "Must not be after to.");
		}
		if (Duration.between(start, end).compareTo(Duration.ofDays(MAX_DAYS)) > 0) {
			throw refuse("The period must not be longer than " + MAX_DAYS + " days.");
		}
		return new ReportPeriod(start, end);
	}

	/** Midnight, so that a chart of the trend doesn't start with a part of a day. */
	private static Instant defaultStart(Instant end) {
		// An end at midnight is not part of the period, so the last day is the one before.
		return end.minusNanos(1)
			.atOffset(ZoneOffset.UTC)
			.toLocalDate()
			.minusDays(DEFAULT_DAYS - 1)
			.atStartOfDay()
			.toInstant(ZoneOffset.UTC);
	}

	private static RequestValidationException refuse(String message) {
		return new RequestValidationException(List.of(new FieldViolation("from", message)));
	}

}
