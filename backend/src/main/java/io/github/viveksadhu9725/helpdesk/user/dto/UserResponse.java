package io.github.viveksadhu9725.helpdesk.user.dto;

import io.github.viveksadhu9725.helpdesk.user.Role;
import io.swagger.v3.oas.annotations.media.Schema;

/** A user as the API shows it. Never contains the password hash. */
public record UserResponse(
		@Schema(example = "42") Long id,
		@Schema(example = "asha@example.com") String email,
		@Schema(example = "Asha Rao") String fullName,
		@Schema(example = "CUSTOMER") Role role) {
}
