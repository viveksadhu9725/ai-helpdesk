package io.github.viveksadhu9725.helpdesk.settings.dto;

import java.time.Instant;

import io.github.viveksadhu9725.helpdesk.settings.SettingType;
import io.swagger.v3.oas.annotations.media.Schema;

/** One setting with its effective value and what an admin needs to change it. */
public record SettingResponse(
		@Schema(example = "ticket.auto_close_days")
		String key,

		@Schema(example = "INTEGER")
		SettingType type,

		@Schema(description = "The value in effect: a JSON boolean or number, depending on the type",
				oneOf = { Boolean.class, Integer.class }, example = "5")
		Object value,

		@Schema(description = "The value used when no admin has changed the setting",
				oneOf = { Boolean.class, Integer.class }, example = "3")
		Object defaultValue,

		@Schema(description = "Whether an admin has stored a value (even one equal to the default)")
		boolean overridden,

		@Schema(example = "1", nullable = true, description = "Smallest allowed value of an INTEGER setting")
		Integer min,

		@Schema(example = "30", nullable = true, description = "Largest allowed value of an INTEGER setting")
		Integer max,

		String description,

		@Schema(nullable = true, description = "When an admin last changed it; null if never")
		Instant updatedAt,

		@Schema(nullable = true, description = "Id of the admin who last changed it; null if never")
		Long updatedBy) {
}
