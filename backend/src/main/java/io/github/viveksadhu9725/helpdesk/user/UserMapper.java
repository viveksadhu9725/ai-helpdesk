package io.github.viveksadhu9725.helpdesk.user;

import io.github.viveksadhu9725.helpdesk.user.dto.UserResponse;

/** Converts users to API responses, so the entity never leaves the service layer. */
public final class UserMapper {

	private UserMapper() {
	}

	public static UserResponse toResponse(User user) {
		return new UserResponse(user.getId(), user.getEmail(), user.getFullName(), user.getRole(), user.isActive(),
				user.getCreatedAt(), user.getLastLoginAt());
	}

}
