package io.github.viveksadhu9725.helpdesk.common.config;

import java.util.List;

/**
 * Thrown at startup when a setting the application cannot work without has no value.
 *
 * <p>A type of its own, so that {@link MissingSettingsFailureAnalyzer} can recognise it and print
 * a short note instead of a stack trace.
 *
 * @see RequiredSettings
 */
public class MissingSettingsException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	private final List<String> missing;

	/**
	 * @param missing one line per missing setting, each naming its environment variable and what
	 * it is for. Never a value.
	 */
	MissingSettingsException(List<String> missing) {
		super(describe(missing));
		this.missing = List.copyOf(missing);
	}

	/** The missing settings, in the order they are reported. */
	public List<String> missing() {
		return this.missing;
	}

	private static String describe(List<String> missing) {
		StringBuilder text = new StringBuilder(missing.size() == 1 ? "A required setting is missing."
				: missing.size() + " required settings are missing.");
		for (String setting : missing) {
			text.append(System.lineSeparator()).append("    ").append(setting);
		}
		return text.toString();
	}

}
