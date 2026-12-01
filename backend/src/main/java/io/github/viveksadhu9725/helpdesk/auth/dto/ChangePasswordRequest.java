package io.github.viveksadhu9725.helpdesk.auth.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

/**
 * A signed-in user changes their own password. The new password follows the same rules as at
 * sign-up (checked by {@code PasswordPolicy} in the service) and must differ from the current one.
 */
public record ChangePasswordRequest(
		@Schema(example = "Secret-pass-2026")
		@NotEmpty(message = "Current password is required.")
		String currentPassword,

		@Schema(example = "Fresh-pass-2027", description = "8 to 72 characters with at least one letter and one digit")
		@NotNull(message = "New password is required.")
		String newPassword) {

	/** Never prints either password, so a request can be logged safely. */
	@Override
	public String toString() {
		return "ChangePasswordRequest[]";
	}

}
