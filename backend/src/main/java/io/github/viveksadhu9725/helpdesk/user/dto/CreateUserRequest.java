package io.github.viveksadhu9725.helpdesk.user.dto;

import io.github.viveksadhu9725.helpdesk.user.Role;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * An admin creates an account. Same field rules as sign-up, plus the role. The password rules are
 * checked by {@code PasswordPolicy} in the service, so every place that sets a password gives the
 * same messages.
 */
public record CreateUserRequest(
		@Schema(example = "ravi@example.com")
		@NotBlank(message = "Email is required.")
		@Email(message = "Email must be a valid email address.")
		@Size(max = 254, message = "Email must be at most 254 characters long.")
		String email,

		@Schema(example = "Ravi Kumar")
		@NotBlank(message = "Full name is required.")
		@Size(max = 100, message = "Full name must be at most 100 characters long.")
		String fullName,

		@Schema(example = "AGENT")
		@NotNull(message = "Role is required.")
		Role role,

		@Schema(example = "Agent-pass-2026", description = "8 to 72 characters with at least one letter and one digit")
		@NotNull(message = "Password is required.")
		String password) {

	/** Surrounding spaces are removed before validation, so " Ravi " is stored as "Ravi". */
	public CreateUserRequest {
		email = email == null ? null : email.strip();
		fullName = fullName == null ? null : fullName.strip();
	}

	/** Leaves the password out, so a request can be logged safely. */
	@Override
	public String toString() {
		return "CreateUserRequest[email=" + email + ", fullName=" + fullName + ", role=" + role + "]";
	}

}
