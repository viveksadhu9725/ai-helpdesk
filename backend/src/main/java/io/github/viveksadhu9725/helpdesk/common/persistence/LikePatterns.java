package io.github.viveksadhu9725.helpdesk.common.persistence;

/**
 * Patterns for SQL {@code LIKE}. {@code %} and {@code _} are wildcards there, but someone who
 * searches for "50%" or "a_b" means exactly that, so both are escaped. Queries must name
 * {@link #ESCAPE} as their escape character.
 */
public final class LikePatterns {

	public static final char ESCAPE = '\\';

	private LikePatterns() {
	}

	/** Matches every value that has {@code text} somewhere in it. */
	public static String contains(String text) {
		return "%" + text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
	}

}
