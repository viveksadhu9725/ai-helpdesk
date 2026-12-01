package io.github.viveksadhu9725.helpdesk.user;

import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import io.github.viveksadhu9725.helpdesk.common.error.ForbiddenException;

class AdminAccessTest {

	private final UserRepository users = mock(UserRepository.class);

	private final AdminAccess adminAccess = new AdminAccess(users);

	@Test
	void anActiveAdminPasses() {
		stored(Role.ADMIN, true);

		assertThatNoException().isThrownBy(() -> adminAccess.requireActiveAdmin(7L));
	}

	@Test
	void aDemotedAdminIsRefused() {
		stored(Role.AGENT, true);

		assertThatExceptionOfType(ForbiddenException.class).isThrownBy(() -> adminAccess.requireActiveAdmin(7L))
			.withMessage(AdminAccess.NO_LONGER_ADMIN);
	}

	@Test
	void aDeactivatedAdminIsRefused() {
		stored(Role.ADMIN, false);

		assertThatExceptionOfType(ForbiddenException.class).isThrownBy(() -> adminAccess.requireActiveAdmin(7L));
	}

	@Test
	void anUnknownUserIsRefused() {
		when(users.findById(7L)).thenReturn(Optional.empty());

		assertThatExceptionOfType(ForbiddenException.class).isThrownBy(() -> adminAccess.requireActiveAdmin(7L));
	}

	private void stored(Role role, boolean active) {
		User user = new User("admin@example.com", "hash", "Admin", role);
		ReflectionTestUtils.setField(user, "id", 7L);
		if (!active) {
			user.deactivate();
		}
		when(users.findById(7L)).thenReturn(Optional.of(user));
	}

}
