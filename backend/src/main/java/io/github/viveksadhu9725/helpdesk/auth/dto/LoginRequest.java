package io.github.viveksadhu9725.helpdesk.auth.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

/** Login form. Only presence is checked here: whether the pair is right is the service's job. */
public record LoginRequest(
		@Schema(example = "asha@example.com")
		@NotBlank(message = "Email is required.")
		@Size(max = 254, message = "Email must be at most 254 characters long.")
		String email,

		@Schema(example = "Secret-pass-2026")
		@NotEmpty(message = "Password is required.")
		String password) {

	/** Leaves the password out, so a request can be logged safely. */
	@Override
	public String toString() {
		return "LoginRequest[email=" + email + "]";
	}

}
