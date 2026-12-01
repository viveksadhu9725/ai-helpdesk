package io.github.viveksadhu9725.helpdesk.user.dto;

import io.github.viveksadhu9725.helpdesk.user.Role;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Size;

/**
 * A partial update by an admin: every field is optional, and a missing (or null) field is left
 * unchanged. Email and password can't be changed here.
 */
public record UpdateUserRequest(
		@Schema(example = "Ravi K.", nullable = true)
		@Size(min = 1, max = 100, message = "Full name must be 1 to 100 characters long.")
		String fullName,

		@Schema(example = "ADMIN", nullable = true)
		Role role,

		@Schema(example = "false", nullable = true, description = "false disables the account and ends its sessions")
		Boolean active) {

	/** A name of only spaces becomes empty and is rejected by the size rule. */
	public UpdateUserRequest {
		fullName = fullName == null ? null : fullName.strip();
	}

}
