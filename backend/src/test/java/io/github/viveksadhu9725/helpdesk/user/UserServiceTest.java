package io.github.viveksadhu9725.helpdesk.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.sql.SQLException;
import java.util.List;
import java.util.Optional;

import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Pageable;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import io.github.viveksadhu9725.helpdesk.auth.RefreshTokenService;
import io.github.viveksadhu9725.helpdesk.auth.RevokeReason;
import io.github.viveksadhu9725.helpdesk.common.error.ConflictException;
import io.github.viveksadhu9725.helpdesk.common.error.FieldViolation;
import io.github.viveksadhu9725.helpdesk.common.error.ForbiddenException;
import io.github.viveksadhu9725.helpdesk.common.error.NotFoundException;
import io.github.viveksadhu9725.helpdesk.common.error.RequestValidationException;
import io.github.viveksadhu9725.helpdesk.user.dto.CreateUserRequest;
import io.github.viveksadhu9725.helpdesk.user.dto.UpdateUserRequest;
import io.github.viveksadhu9725.helpdesk.user.dto.UserResponse;

class UserServiceTest {

	private static final long ACTOR_ID = 1L;

	private static final String PASSWORD = "Agent-pass-2026";

	private final UserRepository users = mock(UserRepository.class);

	// Low strength keeps the tests fast; the behaviour is the same as strength 12.
	private final PasswordEncoder encoder = new BCryptPasswordEncoder(4);

	private final RefreshTokenService refreshTokens = mock(RefreshTokenService.class);

	private final UserService service = new UserService(users, encoder, new PasswordPolicy(), refreshTokens,
			new AdminAccess(users));

	private User actor;

	@BeforeEach
	void setUp() {
		actor = user(ACTOR_ID, Role.ADMIN, true);
		when(users.findById(ACTOR_ID)).thenReturn(Optional.of(actor));
		when(users.saveAndFlush(any(User.class))).thenAnswer(invocation -> {
			User saved = invocation.getArgument(0);
			ReflectionTestUtils.setField(saved, "id", 50L);
			return saved;
		});
	}

	// --- create ---

	@Test
	void createSavesAnActiveUserWithTheNormalizedEmailAndAHashedPassword() {
		UserResponse created = service.create(ACTOR_ID, new CreateUserRequest(" Ravi@Example.com ", "Ravi Kumar", Role.AGENT,
				PASSWORD));

		assertThat(created.id()).isEqualTo(50L);
		assertThat(created.email()).isEqualTo("ravi@example.com");
		assertThat(created.role()).isEqualTo(Role.AGENT);
		assertThat(created.active()).isTrue();
		verify(users).saveAndFlush(argThat(
				user -> encoder.matches(PASSWORD, user.getPasswordHash()) && !PASSWORD.equals(user.getPasswordHash())));
	}

	@Test
	void createCanMakeAnAdminOrACustomer() {
		assertThat(service.create(ACTOR_ID, new CreateUserRequest("a@example.com", "A", Role.ADMIN, PASSWORD)).role())
			.isEqualTo(Role.ADMIN);
		assertThat(service.create(ACTOR_ID, new CreateUserRequest("c@example.com", "C", Role.CUSTOMER, PASSWORD)).role())
			.isEqualTo(Role.CUSTOMER);
	}

	@Test
	void createRejectsAWeakPasswordWithFieldErrors() {
		var ex = catchValidation(
				() -> service.create(ACTOR_ID, new CreateUserRequest("ravi@example.com", "Ravi", Role.AGENT, "short")));

		assertThat(ex.getErrors()).extracting(FieldViolation::field).containsOnly("password");
		assertThat(ex.getErrors()).extracting(FieldViolation::message)
			.contains("Password must be at least 8 characters long.", "Password must contain at least one digit.");
		verify(users, never()).saveAndFlush(any());
	}

	@Test
	void createRejectsAnEmailThatIsAlreadyRegistered() {
		when(users.existsByEmail("ravi@example.com")).thenReturn(true);

		assertThatExceptionOfType(ConflictException.class)
			.isThrownBy(() -> service.create(ACTOR_ID, new CreateUserRequest("RAVI@example.com", "Ravi", Role.AGENT, PASSWORD)))
			.withMessage(UserService.EMAIL_TAKEN);
		verify(users, never()).saveAndFlush(any());
	}

	@Test
	void createTurnsAParallelInsertOfTheSameEmailIntoAConflict() {
		when(users.saveAndFlush(any(User.class))).thenThrow(new DataIntegrityViolationException("duplicate",
				new ConstraintViolationException("duplicate", new SQLException(), "users_email_key")));

		assertThatExceptionOfType(ConflictException.class)
			.isThrownBy(() -> service.create(ACTOR_ID, new CreateUserRequest("ravi@example.com", "Ravi", Role.AGENT, PASSWORD)))
			.withMessage(UserService.EMAIL_TAKEN);
	}

	@Test
	void createLetsOtherIntegrityErrorsThrough() {
		var other = new DataIntegrityViolationException("other",
				new ConstraintViolationException("other", new SQLException(), "users_role_check"));
		when(users.saveAndFlush(any(User.class))).thenThrow(other);

		assertThatExceptionOfType(DataIntegrityViolationException.class)
			.isThrownBy(() -> service.create(ACTOR_ID, new CreateUserRequest("ravi@example.com", "Ravi", Role.AGENT, PASSWORD)));
	}

	// --- get ---

	@Test
	void getReturnsTheUser() {
		User agent = stored(user(5L, Role.AGENT, true));

		assertThat(service.get(ACTOR_ID, 5L).email()).isEqualTo(agent.getEmail());
	}

	@Test
	void getOfAnUnknownIdIsNotFound() {
		assertThatExceptionOfType(NotFoundException.class).isThrownBy(() -> service.get(ACTOR_ID, 99L))
			.withMessage(UserService.USER_NOT_FOUND);
	}

	// --- update: partial changes ---

	@Test
	void updateChangesOnlyTheFieldsThatAreGiven() {
		User agent = stored(user(5L, Role.AGENT, true));

		UserResponse updated = service.update(ACTOR_ID, 5L, new UpdateUserRequest("Ravi K.", null, null));

		assertThat(updated.fullName()).isEqualTo("Ravi K.");
		assertThat(agent.getRole()).isEqualTo(Role.AGENT);
		assertThat(agent.isActive()).isTrue();
		verifyNoInteractions(refreshTokens);
	}

	@Test
	void aNameOnlyChangeDoesNotLockTheAdmins() {
		stored(user(5L, Role.AGENT, true));

		service.update(ACTOR_ID, 5L, new UpdateUserRequest("Ravi K.", null, null));

		verify(users, never()).lockActiveByRole(any());
	}

	@Test
	void anEmptyUpdateChangesNothing() {
		User agent = stored(user(5L, Role.AGENT, true));

		UserResponse updated = service.update(ACTOR_ID, 5L, new UpdateUserRequest(null, null, null));

		assertThat(updated.fullName()).isEqualTo(agent.getFullName());
		assertThat(updated.role()).isEqualTo(Role.AGENT);
		assertThat(updated.active()).isTrue();
		verifyNoInteractions(refreshTokens);
	}

	@Test
	void updateOfAnUnknownIdIsNotFound() {
		admins(actor);

		assertThatExceptionOfType(NotFoundException.class)
			.isThrownBy(() -> service.update(ACTOR_ID, 99L, new UpdateUserRequest(null, null, false)))
			.withMessage(UserService.USER_NOT_FOUND);
		verifyNoInteractions(refreshTokens);
	}

	// --- update: sessions ---

	@Test
	void deactivatingAUserEndsAllTheirSessions() {
		User agent = stored(user(5L, Role.AGENT, true));
		admins(actor);

		UserResponse updated = service.update(ACTOR_ID, 5L, new UpdateUserRequest(null, null, false));

		assertThat(updated.active()).isFalse();
		assertThat(agent.isActive()).isFalse();
		verify(refreshTokens).endAllSessions(5L, RevokeReason.USER_DISABLED);
	}

	@Test
	void changingTheRoleEndsAllSessions() {
		User agent = stored(user(5L, Role.AGENT, true));
		admins(actor);

		service.update(ACTOR_ID, 5L, new UpdateUserRequest(null, Role.CUSTOMER, null));

		assertThat(agent.getRole()).isEqualTo(Role.CUSTOMER);
		verify(refreshTokens).endAllSessions(5L, RevokeReason.ROLE_CHANGED);
	}

	@Test
	void sendingTheCurrentRoleAgainIsNotARoleChange() {
		stored(user(5L, Role.AGENT, true));
		admins(actor);

		service.update(ACTOR_ID, 5L, new UpdateUserRequest(null, Role.AGENT, true));

		verifyNoInteractions(refreshTokens);
	}

	@Test
	void deactivatingAndChangingTheRoleTogetherEndsTheSessionsOnceAsDisabled() {
		stored(user(5L, Role.AGENT, true));
		admins(actor);

		service.update(ACTOR_ID, 5L, new UpdateUserRequest(null, Role.CUSTOMER, false));

		verify(refreshTokens).endAllSessions(5L, RevokeReason.USER_DISABLED);
		verify(refreshTokens, never()).endAllSessions(5L, RevokeReason.ROLE_CHANGED);
	}

	@Test
	void aDisabledUserCanBeReactivated() {
		User agent = stored(user(5L, Role.AGENT, false));
		admins(actor);

		UserResponse updated = service.update(ACTOR_ID, 5L, new UpdateUserRequest(null, null, true));

		assertThat(updated.active()).isTrue();
		assertThat(agent.isActive()).isTrue();
		verifyNoInteractions(refreshTokens);
	}

	@Test
	void aCustomerCanBePromotedToAdmin() {
		User customer = stored(user(5L, Role.CUSTOMER, true));
		admins(actor);

		service.update(ACTOR_ID, 5L, new UpdateUserRequest(null, Role.ADMIN, null));

		assertThat(customer.getRole()).isEqualTo(Role.ADMIN);
		verify(refreshTokens).endAllSessions(5L, RevokeReason.ROLE_CHANGED);
	}

	// --- update: self-protection ---

	@Test
	void anAdminCannotDeactivateThemselves() {
		stored(actor);
		admins(actor, user(2L, Role.ADMIN, true));

		assertThatExceptionOfType(ConflictException.class)
			.isThrownBy(() -> service.update(ACTOR_ID, ACTOR_ID, new UpdateUserRequest(null, null, false)))
			.withMessage(UserService.CANNOT_CHANGE_SELF);
		assertThat(actor.isActive()).isTrue();
		verifyNoInteractions(refreshTokens);
	}

	@Test
	void anAdminCannotChangeTheirOwnRole() {
		stored(actor);
		admins(actor, user(2L, Role.ADMIN, true));

		assertThatExceptionOfType(ConflictException.class)
			.isThrownBy(() -> service.update(ACTOR_ID, ACTOR_ID, new UpdateUserRequest(null, Role.AGENT, null)))
			.withMessage(UserService.CANNOT_CHANGE_SELF);
		assertThat(actor.getRole()).isEqualTo(Role.ADMIN);
	}

	@Test
	void anAdminCanChangeTheirOwnName() {
		stored(actor);

		assertThat(service.update(ACTOR_ID, ACTOR_ID, new UpdateUserRequest("New Name", null, null)).fullName())
			.isEqualTo("New Name");
	}

	@Test
	void anAdminMaySendTheirOwnRoleAndActiveFlagUnchanged() {
		stored(actor);
		admins(actor);

		assertThat(service.update(ACTOR_ID, ACTOR_ID, new UpdateUserRequest(null, Role.ADMIN, true)).role())
			.isEqualTo(Role.ADMIN);
	}

	// --- update: last active admin ---

	@Test
	void theLastActiveAdminCannotBeDemoted() {
		// Reachable when the acting admin was demoted a moment ago: their access token still says ADMIN.
		User lastAdmin = stored(user(2L, Role.ADMIN, true));
		admins(lastAdmin);

		assertThatExceptionOfType(ConflictException.class)
			.isThrownBy(() -> service.update(ACTOR_ID, 2L, new UpdateUserRequest(null, Role.AGENT, null)))
			.withMessage(UserService.LAST_ADMIN);
		assertThat(lastAdmin.getRole()).isEqualTo(Role.ADMIN);
		verifyNoInteractions(refreshTokens);
	}

	@Test
	void theLastActiveAdminCannotBeDeactivated() {
		User lastAdmin = stored(user(2L, Role.ADMIN, true));
		admins(lastAdmin);

		assertThatExceptionOfType(ConflictException.class)
			.isThrownBy(() -> service.update(ACTOR_ID, 2L, new UpdateUserRequest(null, null, false)))
			.withMessage(UserService.LAST_ADMIN);
		assertThat(lastAdmin.isActive()).isTrue();
	}

	@Test
	void anAdminCanBeDemotedWhileAnotherActiveAdminRemains() {
		User other = stored(user(2L, Role.ADMIN, true));
		admins(actor, other);

		service.update(ACTOR_ID, 2L, new UpdateUserRequest(null, Role.AGENT, null));

		assertThat(other.getRole()).isEqualTo(Role.AGENT);
	}

	@Test
	void anInactiveAdminCanBeDemotedEvenWhenOnlyOneActiveAdminExists() {
		User inactiveAdmin = stored(user(2L, Role.ADMIN, false));
		admins(actor);

		service.update(ACTOR_ID, 2L, new UpdateUserRequest(null, Role.AGENT, null));

		assertThat(inactiveAdmin.getRole()).isEqualTo(Role.AGENT);
	}

	@Test
	void theActiveAdminsAreLockedBeforeTheUserIsLoaded() {
		stored(user(2L, Role.ADMIN, true));
		admins(actor, user(2L, Role.ADMIN, true));

		service.update(ACTOR_ID, 2L, new UpdateUserRequest(null, Role.AGENT, null));

		var order = inOrder(users);
		order.verify(users).lockActiveByRole(Role.ADMIN);
		order.verify(users).findByIdForUpdate(2L);
	}

	// --- the caller must still be an active admin ---

	@Test
	void aDeactivatedAdminCannotReactivateThemselves() {
		actor.deactivate();
		stored(actor);
		admins();

		assertThatExceptionOfType(ForbiddenException.class)
			.isThrownBy(() -> service.update(ACTOR_ID, ACTOR_ID, new UpdateUserRequest(null, null, true)))
			.withMessage(UserService.NO_LONGER_ADMIN);
		assertThat(actor.isActive()).isFalse();
	}

	@Test
	void aDemotedAdminCannotChangeOtherUsers() {
		actor.changeRole(Role.AGENT);
		User agent = stored(user(5L, Role.AGENT, true));
		admins(user(2L, Role.ADMIN, true));

		assertThatExceptionOfType(ForbiddenException.class)
			.isThrownBy(() -> service.update(ACTOR_ID, 5L, new UpdateUserRequest(null, null, false)));
		assertThatExceptionOfType(ForbiddenException.class)
			.isThrownBy(() -> service.update(ACTOR_ID, 5L, new UpdateUserRequest("Renamed", null, null)));
		assertThat(agent.isActive()).isTrue();
		assertThat(agent.getFullName()).isEqualTo("User 5");
		verifyNoInteractions(refreshTokens);
	}

	@Test
	void aFormerAdminCannotCreateListOrViewUsers() {
		actor.deactivate();
		stored(user(5L, Role.AGENT, true));

		assertThatExceptionOfType(ForbiddenException.class).isThrownBy(
				() -> service.create(ACTOR_ID, new CreateUserRequest("x@example.com", "X", Role.ADMIN, PASSWORD)));
		assertThatExceptionOfType(ForbiddenException.class)
			.isThrownBy(() -> service.list(ACTOR_ID, null, null, null, Pageable.unpaged()));
		assertThatExceptionOfType(ForbiddenException.class).isThrownBy(() -> service.get(ACTOR_ID, 5L));
		verify(users, never()).saveAndFlush(any());
	}

	@Test
	void aCallerWhoNoLongerExistsIsForbidden() {
		when(users.findById(ACTOR_ID)).thenReturn(Optional.empty());

		assertThatExceptionOfType(ForbiddenException.class).isThrownBy(() -> service.get(ACTOR_ID, 5L));
	}

	@Test
	void deactivatingWhileChangingTheRoleAlsoAppliesTheRole() {
		User agent = stored(user(5L, Role.AGENT, true));
		admins(actor);

		service.update(ACTOR_ID, 5L, new UpdateUserRequest("New", Role.CUSTOMER, false));

		assertThat(agent.getRole()).isEqualTo(Role.CUSTOMER);
		assertThat(agent.isActive()).isFalse();
		assertThat(agent.getFullName()).isEqualTo("New");
	}

	private User stored(User user) {
		when(users.findById(user.getId())).thenReturn(Optional.of(user));
		when(users.findByIdForUpdate(user.getId())).thenReturn(Optional.of(user));
		return user;
	}

	private void admins(User... activeAdmins) {
		when(users.lockActiveByRole(Role.ADMIN)).thenReturn(List.of(activeAdmins));
	}

	private static User user(long id, Role role, boolean active) {
		User user = new User("user" + id + "@example.com", "hash", "User " + id, role);
		ReflectionTestUtils.setField(user, "id", id);
		if (!active) {
			user.deactivate();
		}
		return user;
	}

	private static RequestValidationException catchValidation(Runnable call) {
		return catchThrowableOfType(RequestValidationException.class, call::run);
	}

}
