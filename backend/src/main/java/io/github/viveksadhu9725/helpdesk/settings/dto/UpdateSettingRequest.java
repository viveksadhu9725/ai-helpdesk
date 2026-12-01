package io.github.viveksadhu9725.helpdesk.settings.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

/**
 * A new value for one setting. JSON booleans and numbers are accepted as well as text
 * ({@code true}, {@code 5} or {@code "5"}); the setting's type decides what is valid.
 */
public record UpdateSettingRequest(
		@Schema(example = "5", oneOf = { Boolean.class, Integer.class, String.class })
		@NotNull(message = "Value is required.")
		String value) {
}
