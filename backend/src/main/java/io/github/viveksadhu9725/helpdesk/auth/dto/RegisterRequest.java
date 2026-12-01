package io.github.viveksadhu9725.helpdesk.auth.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Sign-up form. The password rules (8 to 72 characters, a letter and a digit) are checked by
 * {@code PasswordPolicy} in the service, so every place that sets a password gives the same messages.
 */
public record RegisterRequest(
		@Schema(example = "asha@example.com")
		@NotBlank(message = "Email is required.")
		@Email(message = "Email must be a valid email address.")
		@Size(max = 254, message = "Email must be at most 254 characters long.")
		String email,

		@Schema(example = "Secret-pass-2026", description = "8 to 72 characters with at least one letter and one digit")
		@NotNull(message = "Password is required.")
		String password,

		@Schema(example = "Asha Rao")
		@NotBlank(message = "Full name is required.")
		@Size(max = 100, message = "Full name must be at most 100 characters long.")
		String fullName) {

	/** Surrounding spaces are removed before validation, so " Asha " is stored as "Asha". */
	public RegisterRequest {
		email = email == null ? null : email.strip();
		fullName = fullName == null ? null : fullName.strip();
	}

	/** Leaves the password out, so a request can be logged safely. */
	@Override
	public String toString() {
		return "RegisterRequest[email=" + email + ", fullName=" + fullName + "]";
	}

}
