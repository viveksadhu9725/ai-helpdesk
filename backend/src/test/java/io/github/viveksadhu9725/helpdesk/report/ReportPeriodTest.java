package io.github.viveksadhu9725.helpdesk.report;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;

import org.junit.jupiter.api.Test;

/** What a missing start or end means. Refused periods are in ReportApiTest. */
class ReportPeriodTest {

	private static final Instant NOW = Instant.parse("2026-12-08T09:30:00Z");

	@Test
	void theDefaultIsTodayAndThe29DaysBefore() {
		assertThat(ReportPeriod.of(null, null, NOW)).isEqualTo(period("2026-11-09T00:00:00Z", "2026-12-08T09:30:00Z"));
	}

	@Test
	void withoutAnEndItEndsNow() {
		assertThat(ReportPeriod.of(Instant.parse("2026-12-01T12:00:00Z"), null, NOW))
			.isEqualTo(period("2026-12-01T12:00:00Z", "2026-12-08T09:30:00Z"));
	}

	@Test
	void withoutAStartItHas30DaysUpToTheEnd() {
		assertThat(ReportPeriod.of(null, Instant.parse("2026-10-15T18:00:00Z"), NOW))
			.isEqualTo(period("2026-09-16T00:00:00Z", "2026-10-15T18:00:00Z"));
	}

	/** Midnight belongs to the next day, so the last of the 30 days is 30 November. */
	@Test
	void anEndAtMidnightDoesNotCountAsADay() {
		assertThat(ReportPeriod.of(null, Instant.parse("2026-12-01T00:00:00Z"), NOW))
			.isEqualTo(period("2026-11-01T00:00:00Z", "2026-12-01T00:00:00Z"));
	}

	private static ReportPeriod period(String from, String to) {
		return new ReportPeriod(Instant.parse(from), Instant.parse(to));
	}

}
