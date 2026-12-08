package io.github.viveksadhu9725.helpdesk.report;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

import io.github.viveksadhu9725.helpdesk.common.error.FieldViolation;
import io.github.viveksadhu9725.helpdesk.common.error.RequestValidationException;

/** How long one bucket of the trend is. Days and weeks are those of UTC, and weeks start on Monday. */
enum TrendInterval {

	DAY(1), WEEK(7);

	/** UTC has no daylight saving time, so every day has 24 hours. */
	private final Duration length;

	TrendInterval(int days) {
		this.length = Duration.ofDays(days);
	}

	/** @throws RequestValidationException for anything but {@code day} and {@code week} */
	static TrendInterval of(String text) {
		return Stream.of(values())
			.filter(interval -> interval.text().equals(text))
			.findFirst()
			.orElseThrow(() -> new RequestValidationException(
					List.of(new FieldViolation("interval", "Must be day or week."))));
	}

	/** As in the API, and as PostgreSQL's {@code date_trunc} calls it. */
	String text() {
		return name().toLowerCase(Locale.ROOT);
	}

	/** When the day or week of this moment began, the same as {@code date_trunc} in UTC. */
	Instant startOf(Instant moment) {
		LocalDate day = moment.atOffset(ZoneOffset.UTC).toLocalDate();
		LocalDate first = this == WEEK ? day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)) : day;
		return first.atStartOfDay().toInstant(ZoneOffset.UTC);
	}

	Instant next(Instant start) {
		return start.plus(length);
	}

}
