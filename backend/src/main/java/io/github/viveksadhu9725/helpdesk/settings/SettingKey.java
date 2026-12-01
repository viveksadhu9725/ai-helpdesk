package io.github.viveksadhu9725.helpdesk.settings;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Every setting an admin can change: its key, type, default and allowed range. This list is the
 * whitelist; any other key is unknown. The database accepts the same keys only (check constraint
 * {@code app_settings_key_check}), so adding a setting needs a constant here and a migration.
 */
public enum SettingKey {

	AUTO_APPLY_CLASSIFICATION("ai.auto_apply_classification", SettingType.BOOLEAN, "false", null, null,
			"Apply the AI's suggested category and priority to new tickets at once, without an agent accepting them."),

	AUTO_CLOSE_DAYS("ticket.auto_close_days", SettingType.INTEGER, "3", 1, 30,
			"Days after which a resolved ticket closes by itself if the customer does not react."),

	REOPEN_WINDOW_DAYS("ticket.reopen_window_days", SettingType.INTEGER, "7", 1, 30,
			"Days after resolution during which the customer can still reopen a ticket.");

	private static final Pattern WHOLE_NUMBER = Pattern.compile("[+-]?\\d+");

	private final String key;

	private final SettingType type;

	private final String defaultValue;

	private final Integer min;

	private final Integer max;

	private final String description;

	SettingKey(String key, SettingType type, String defaultValue, Integer min, Integer max, String description) {
		this.key = key;
		this.type = type;
		this.defaultValue = defaultValue;
		this.min = min;
		this.max = max;
		this.description = description;
	}

	/** The setting with exactly this key, for example {@code ticket.auto_close_days}. */
	public static Optional<SettingKey> fromKey(String key) {
		return Arrays.stream(values()).filter(setting -> setting.key.equals(key)).findFirst();
	}

	/**
	 * Why {@code raw} is not a valid value for this setting, or empty if it is. Surrounding spaces
	 * are ignored, and booleans may be written in any case.
	 */
	public Optional<String> violation(String raw) {
		String value = raw.strip();
		return switch (type) {
			case BOOLEAN -> value.equalsIgnoreCase("true") || value.equalsIgnoreCase("false") ? Optional.empty()
					: Optional.of("Must be true or false.");
			case INTEGER -> integerViolation(value);
		};
	}

	/** The form a valid value is stored in: {@code " TRUE "} becomes {@code "true"}, {@code "05"} becomes {@code "5"}. */
	public String canonical(String raw) {
		String value = raw.strip();
		return switch (type) {
			case BOOLEAN -> value.toLowerCase(Locale.ROOT);
			case INTEGER -> String.valueOf(Integer.parseInt(value));
		};
	}

	/** A stored (canonical) value as a {@code Boolean} or an {@code Integer}, for the API and other code. */
	public Object typedValue(String canonical) {
		return switch (type) {
			case BOOLEAN -> Boolean.valueOf(canonical);
			case INTEGER -> Integer.valueOf(canonical);
		};
	}

	private Optional<String> integerViolation(String value) {
		if (!WHOLE_NUMBER.matcher(value).matches()) {
			return Optional.of("Must be a whole number.");
		}
		// BigInteger, so a huge number gets the range message instead of overflowing.
		BigInteger number = new BigInteger(value);
		if (number.compareTo(BigInteger.valueOf(min)) < 0 || number.compareTo(BigInteger.valueOf(max)) > 0) {
			return Optional.of("Must be between " + min + " and " + max + ".");
		}
		return Optional.empty();
	}

	public String key() {
		return key;
	}

	public SettingType type() {
		return type;
	}

	public String defaultValue() {
		return defaultValue;
	}

	/** The smallest allowed value of an INTEGER setting; null for other types. */
	public Integer min() {
		return min;
	}

	/** The largest allowed value of an INTEGER setting; null for other types. */
	public Integer max() {
		return max;
	}

	public String description() {
		return description;
	}

}
