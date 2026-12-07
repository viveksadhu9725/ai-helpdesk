package io.github.viveksadhu9725.helpdesk.sla;

import java.time.Instant;

/** The rules about SLA deadlines. Knows no database and no clock: the caller says what time it is. */
public final class SlaCalculator {

	private SlaCalculator() {
	}

	/** A deadline is missed from its exact moment on. */
	public static boolean isMissed(Instant dueAt, Instant now) {
		return !dueAt.isAfter(now);
	}

	/** For each of the two deadlines the earlier one. */
	public static SlaDueTimes stricter(SlaDueTimes one, SlaDueTimes other) {
		return new SlaDueTimes(earlier(one.firstResponseDueAt(), other.firstResponseDueAt()),
				earlier(one.resolutionDueAt(), other.resolutionDueAt()));
	}

	private static Instant earlier(Instant one, Instant other) {
		return one.isBefore(other) ? one : other;
	}

}
