package io.github.viveksadhu9725.helpdesk.user.dto;

import java.time.Instant;

import io.github.viveksadhu9725.helpdesk.user.Role;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * A user as the API shows it. Never contains the password hash.
 *
 * @param lastLoginAt null until the first login
 */
public record UserResponse(
		@Schema(example = "42") Long id,
		@Schema(example = "asha@example.com") String email,
		@Schema(example = "Asha Rao") String fullName,
		@Schema(example = "CUSTOMER") Role role,
		@Schema(example = "true") boolean active,
		@Schema(example = "2026-12-01T09:30:00Z") Instant createdAt,
		@Schema(example = "2026-12-02T08:15:00Z", nullable = true) Instant lastLoginAt) {
}
