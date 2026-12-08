package io.github.viveksadhu9725.helpdesk.demo;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** How the demo files write down times. */
final class DemoTimes {

	/** The institute is in India, so "at 10:20" means 10:20 there. */
	private static final ZoneId INDIA = ZoneId.of("Asia/Kolkata");

	private static final Pattern DURATION = Pattern.compile("(?:(\\d+)d)? ?(?:(\\d+)h)? ?(?:(\\d+)m)?");

	private static final Pattern DAY = Pattern.compile("(\\d+)d ago at (\\d\\d:\\d\\d)");

	private DemoTimes() {
	}

	/** @param text {@code 41d ago at 10:20}, or {@code 5h 20m ago} for what must be exactly that long ago */
	static Instant createdAt(String text, Instant now) {
		Matcher day = DAY.matcher(text);
		if (day.matches()) {
			try {
				return now.atZone(INDIA)
					.toLocalDate()
					.minusDays(Long.parseLong(day.group(1)))
					.atTime(LocalTime.parse(day.group(2)))
					.atZone(INDIA)
					.toInstant();
			}
			catch (DateTimeException ex) {
				throw unreadable(text);
			}
		}
		if (!text.endsWith(" ago")) {
			throw unreadable(text);
		}
		try {
			return now.minus(duration(text.substring(0, text.length() - " ago".length())));
		}
		catch (IllegalArgumentException ex) {
			throw unreadable(text);
		}
	}

	/** @param text for example {@code 45m}, {@code 3h 10m} or {@code 2d 4h} */
	static Duration duration(String text) {
		Matcher parts = DURATION.matcher(text);
		if (text.isBlank() || !parts.matches()) {
			throw unreadable(text);
		}
		return Duration.ofDays(number(parts.group(1)))
			.plusHours(number(parts.group(2)))
			.plusMinutes(number(parts.group(3)));
	}

	private static long number(String digits) {
		return digits == null ? 0 : Long.parseLong(digits);
	}

	private static IllegalArgumentException unreadable(String text) {
		return new IllegalArgumentException("Not a time in the demo files: '" + text + "'");
	}

}
