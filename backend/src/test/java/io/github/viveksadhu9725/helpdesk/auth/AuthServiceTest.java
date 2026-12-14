package io.github.viveksadhu9725.helpdesk.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionOperations;

import io.github.viveksadhu9725.helpdesk.MutableClock;
import io.github.viveksadhu9725.helpdesk.auth.RefreshTokenService.IssuedRefreshToken;
import io.github.viveksadhu9725.helpdesk.auth.RefreshTokenService.Rotation;
import io.github.viveksadhu9725.helpdesk.auth.dto.ChangePasswordRequest;
import io.github.viveksadhu9725.helpdesk.auth.dto.LoginRequest;
import io.github.viveksadhu9725.helpdesk.auth.dto.RegisterRequest;
import io.github.viveksadhu9725.helpdesk.common.error.ConflictException;
import io.github.viveksadhu9725.helpdesk.common.error.FieldViolation;
import io.github.viveksadhu9725.helpdesk.common.error.ForbiddenException;
import io.github.viveksadhu9725.helpdesk.common.error.RateLimitedException;
import io.github.viveksadhu9725.helpdesk.common.error.RequestValidationException;
import io.github.viveksadhu9725.helpdesk.common.error.UnauthorizedException;
import io.github.viveksadhu9725.helpdesk.common.security.JwtConfig;
import io.github.viveksadhu9725.helpdesk.common.security.JwtProperties;
import io.github.viveksadhu9725.helpdesk.user.PasswordPolicy;
import io.github.viveksadhu9725.helpdesk.user.Role;
import io.github.viveksadhu9725.helpdesk.user.User;
import io.github.viveksadhu9725.helpdesk.user.UserRepository;

class AuthServiceTest {

	private static final Instant NOW = Instant.parse("2026-03-01T10:00:00Z");

	private static final String IP = "203.0.113.7";

	private static final String PASSWORD = "Secret-pass-2026";

	private static final String SECRET = "aGVscGRlc2stdGVzdC1vbmx5LXNpZ25pbmcta2V5LTAxMjM0NTY3ODktbmV2ZXItdXNlLW91dHNpZGUtdGVzdHM=";

	private final MutableClock clock = new MutableClock(NOW);

	private final UserRepository users = mock(UserRepository.class);

	// Low strength keeps the tests fast; the behaviour is the same as strength 12.
	private final PasswordEncoder encoder = spy(new BCryptPasswordEncoder(4));

	private final JwtProperties jwtProperties = new JwtProperties(SECRET, Duration.ofMinutes(15));

	private final JwtService jwtService = new JwtService(new JwtConfig().jwtEncoder(jwtProperties), jwtProperties,
			clock);

	/** True while the service's write transaction runs, so tests can see what happens inside it. */
	private final AtomicBoolean inTransaction = new AtomicBoolean();

	private final TransactionOperations transactions = new TransactionOperations() {
		@Override
		public <T> T execute(TransactionCallback<T> action) {
			inTransaction.set(true);
			try {
				return action.doInTransaction(new SimpleTransactionStatus());
			}
			finally {
				inTransaction.set(false);
			}
		}
	};

	private static final IssuedRefreshToken REFRESH_TOKEN = new IssuedRefreshToken("refresh-value",
			NOW.plus(Duration.ofDays(7)));

	private final RefreshTokenService refreshTokens = mock(RefreshTokenService.class);

	private AuthService service;

	@BeforeEach
	void setUp() {
		// Nothing is shared here, which is what a normal installation looks like. The demo's own
		// accounts are covered by SharedDemoAccountsTest, against the real seeded database.
		service = new AuthService(users, encoder, new PasswordPolicy(), jwtService, new LoginRateLimiter(clock), clock,
				transactions, refreshTokens, email -> false);
		when(refreshTokens.issue(any(User.class))).thenReturn(REFRESH_TOKEN);
		when(users.saveAndFlush(any(User.class))).thenAnswer(invocation -> withId(invocation.getArgument(0), 7L));
	}

	@Test
	void registerCreatesACustomerWithNormalizedEmailAndHashedPassword() {
		var response = service.register(new RegisterRequest(" Asha@Example.COM ", PASSWORD, "Asha Rao")).response();

		verify(users).saveAndFlush(argThat(user -> user.getEmail().equals("asha@example.com")
				&& user.getRole() == Role.CUSTOMER && user.isActive() && user.getFullName().equals("Asha Rao")
				&& encoder.matches(PASSWORD, user.getPasswordHash())));
		assertThat(response.user().id()).isEqualTo(7L);
		assertThat(response.user().email()).isEqualTo("asha@example.com");
		assertThat(response.user().role()).isEqualTo(Role.CUSTOMER);
	}

	@Test
	void registerReturnsABearerTokenForTheNewUser() {
		var response = service.register(new RegisterRequest("asha@example.com", PASSWORD, "Asha Rao")).response();

		assertThat(response.tokenType()).isEqualTo("Bearer");
		assertThat(response.expiresIn()).isEqualTo(900);
		var jwt = new JwtConfig().jwtDecoder(jwtProperties, clock).decode(response.accessToken());
		assertThat(jwt.getSubject()).isEqualTo("7");
		assertThat(jwt.getClaimAsString("role")).isEqualTo("CUSTOMER");
	}

	@Test
	void registerRejectsAnEmailThatIsAlreadyRegistered() {
		when(users.existsByEmail("asha@example.com")).thenReturn(true);

		assertThatExceptionOfType(ConflictException.class)
			.isThrownBy(() -> service.register(new RegisterRequest("ASHA@example.com", PASSWORD, "Asha Rao")))
			.withMessage("An account with this email already exists");
		verify(users, never()).saveAndFlush(any());
	}

	@Test
	void registerTurnsAUniqueViolationFromAParallelSignUpIntoAConflict() {
		when(users.saveAndFlush(any(User.class))).thenThrow(integrityViolation("users_email_key"));

		assertThatExceptionOfType(ConflictException.class)
			.isThrownBy(() -> service.register(new RegisterRequest("asha@example.com", PASSWORD, "Asha Rao")));
	}

	@Test
	void registerDoesNotHideOtherIntegrityViolations() {
		var violation = integrityViolation("users_email_normalized_check");
		when(users.saveAndFlush(any(User.class))).thenThrow(violation);

		assertThatExceptionOfType(DataIntegrityViolationException.class)
			.isThrownBy(() -> service.register(new RegisterRequest("asha@example.com", PASSWORD, "Asha Rao")))
			.isSameAs(violation);
	}

	@Test
	void registerRejectsAWeakPasswordWithFieldErrors() {
		var ex = catchThrowableOfType(RequestValidationException.class,
				() -> service.register(new RegisterRequest("asha@example.com", "short", "Asha Rao")));

		assertThat(ex.getErrors()).extracting(FieldViolation::field).containsOnly("password");
		assertThat(ex.getErrors()).extracting(FieldViolation::message)
			.contains("Password must be at least 8 characters long.", "Password must contain at least one digit.");
		verify(users, never()).saveAndFlush(any());
	}

	@Test
	void loginReturnsATokenAndRecordsTheLoginTime() {
		var user = existingUser("asha@example.com", PASSWORD, true);

		var response = service.login(new LoginRequest(" ASHA@example.com", PASSWORD), IP).response();

		assertThat(response.user().id()).isEqualTo(7L);
		assertThat(response.accessToken()).isNotBlank();
		assertThat(user.getLastLoginAt()).isEqualTo(NOW);
	}

	@Test
	void passwordIsCheckedOutsideATransactionAndOnlyTheLoginTimeIsWrittenInOne() {
		existingUser("asha@example.com", PASSWORD, true);
		var checkedInTransaction = new AtomicBoolean(true);
		var writtenInTransaction = new AtomicBoolean(false);
		doAnswer(invocation -> {
			checkedInTransaction.set(inTransaction.get());
			return invocation.callRealMethod();
		}).when(encoder).matches(any(), any());
		when(users.findById(7L)).thenAnswer(invocation -> {
			writtenInTransaction.set(inTransaction.get());
			return users.findByEmail("asha@example.com");
		});

		service.login(new LoginRequest("asha@example.com", PASSWORD), IP);

		// A BCrypt check takes a few hundred milliseconds; holding a pooled connection that long
		// would let a burst of logins starve every other request.
		assertThat(checkedInTransaction).isFalse();
		assertThat(writtenInTransaction).isTrue();
	}

	@Test
	void unknownEmailAndWrongPasswordGiveTheSameError() {
		existingUser("asha@example.com", PASSWORD, true);

		var unknown = catchThrowableOfType(UnauthorizedException.class,
				() -> service.login(new LoginRequest("nobody@example.com", PASSWORD), IP));
		var wrong = catchThrowableOfType(UnauthorizedException.class,
				() -> service.login(new LoginRequest("asha@example.com", "Wrong-pass-2026"), IP));

		assertThat(unknown).hasMessage("Invalid email or password");
		assertThat(wrong).hasMessage(unknown.getMessage());
	}

	@Test
	void unknownEmailStillRunsABcryptCheck() {
		when(users.findByEmail("nobody@example.com")).thenReturn(Optional.empty());

		catchThrowableOfType(UnauthorizedException.class,
				() -> service.login(new LoginRequest("nobody@example.com", PASSWORD), IP));

		// Without this check the "unknown email" answer would come back measurably faster.
		verify(encoder).matches(eq(PASSWORD), argThat(hash -> hash.startsWith("$2")));
	}

	@Test
	void disabledAccountWithTheRightPasswordIsForbidden() {
		var user = existingUser("asha@example.com", PASSWORD, false);

		assertThatExceptionOfType(ForbiddenException.class)
			.isThrownBy(() -> service.login(new LoginRequest("asha@example.com", PASSWORD), IP))
			.withMessage("This account is disabled");
		assertThat(user.getLastLoginAt()).isNull();
	}

	@Test
	void disabledAccountWithAWrongPasswordGetsTheGenericError() {
		existingUser("asha@example.com", PASSWORD, false);

		assertThatExceptionOfType(UnauthorizedException.class)
			.isThrownBy(() -> service.login(new LoginRequest("asha@example.com", "Wrong-pass-2026"), IP))
			.withMessage("Invalid email or password");
	}

	@Test
	void passwordLongerThanBcryptAcceptsIsJustInvalidCredentials() {
		existingUser("asha@example.com", PASSWORD, true);

		assertThatExceptionOfType(UnauthorizedException.class)
			.isThrownBy(() -> service.login(new LoginRequest("asha@example.com", "a1".repeat(100)), IP));
	}

	@Test
	void sixthAttemptWithinAMinuteIsRateLimitedBeforeTheDatabaseIsAsked() {
		for (int i = 0; i < 5; i++) {
			catchThrowableOfType(UnauthorizedException.class,
					() -> service.login(new LoginRequest("Asha@example.com", "Wrong-pass-2026"), IP));
		}
		clock.advance(Duration.ofSeconds(10));
		org.mockito.Mockito.clearInvocations(users);

		var ex = catchThrowableOfType(RateLimitedException.class,
				() -> service.login(new LoginRequest("asha@example.com", PASSWORD), IP));

		assertThat(ex.retryAfterSeconds()).isEqualTo(50);
		verifyNoInteractions(users);
	}

	@Test
	void registerStartsARefreshTokenSessionForTheNewUser() {
		var session = service.register(new RegisterRequest("asha@example.com", PASSWORD, "Asha Rao"));

		assertThat(session.refreshToken()).isSameAs(REFRESH_TOKEN);
		verify(refreshTokens).issue(argThat(user -> user.getId() == 7L));
	}

	@Test
	void loginStartsARefreshTokenSession() {
		var user = existingUser("asha@example.com", PASSWORD, true);

		var session = service.login(new LoginRequest("asha@example.com", PASSWORD), IP);

		assertThat(session.refreshToken()).isSameAs(REFRESH_TOKEN);
		verify(refreshTokens).issue(user);
	}

	@Test
	void failedLoginStartsNoSession() {
		existingUser("asha@example.com", PASSWORD, true);

		assertThatExceptionOfType(UnauthorizedException.class)
			.isThrownBy(() -> service.login(new LoginRequest("asha@example.com", "Wrong-pass-2026"), IP));
		verifyNoInteractions(refreshTokens);
	}

	@Test
	void refreshIssuesAnAccessTokenForTheTokenOwnerAndReturnsTheNextRefreshToken() {
		var user = withId(new User("asha@example.com", "hash", "Asha Rao", Role.AGENT), 7L);
		var next = new IssuedRefreshToken("next-value", NOW.plus(Duration.ofDays(7)));
		when(refreshTokens.rotate("refresh-value")).thenReturn(new Rotation(user, next));

		var session = service.refresh("refresh-value");

		assertThat(session.refreshToken()).isSameAs(next);
		assertThat(session.response().user().id()).isEqualTo(7L);
		var jwt = new JwtConfig().jwtDecoder(jwtProperties, clock).decode(session.response().accessToken());
		assertThat(jwt.getSubject()).isEqualTo("7");
		assertThat(jwt.getClaimAsString("role")).isEqualTo("AGENT");
	}

	@Test
	void logoutEndsTheRefreshTokenSession() {
		service.logout("refresh-value");

		verify(refreshTokens).logout("refresh-value");
	}

	@Test
	void currentUserIsLoadedFromTheTokenSubject() {
		var user = withId(new User("asha@example.com", "hash", "Asha Rao", Role.AGENT), 7L);
		when(users.findById(7L)).thenReturn(Optional.of(user));

		var response = service.currentUser("7");

		assertThat(response.email()).isEqualTo("asha@example.com");
		assertThat(response.role()).isEqualTo(Role.AGENT);
	}

	@Test
	void currentUserThatNoLongerExistsIsUnauthorized() {
		when(users.findById(7L)).thenReturn(Optional.empty());

		assertThatExceptionOfType(UnauthorizedException.class).isThrownBy(() -> service.currentUser("7"));
	}

	@Test
	void currentUserThatWasDisabledIsUnauthorized() {
		var user = withId(new User("asha@example.com", "hash", "Asha Rao", Role.AGENT), 7L);
		user.deactivate();
		when(users.findById(7L)).thenReturn(Optional.of(user));

		assertThatExceptionOfType(UnauthorizedException.class).isThrownBy(() -> service.currentUser("7"));
	}

	@Test
	void currentUserWithANonNumericSubjectIsUnauthorized() {
		assertThatExceptionOfType(UnauthorizedException.class).isThrownBy(() -> service.currentUser("abc"));
	}

	// --- change password ---

	private static final String NEW_PASSWORD = "Fresh-pass-2027";

	@Test
	void changePasswordStoresTheNewHashAndEndsTheOtherSessions() {
		User user = lockableUser(PASSWORD, true);
		AtomicBoolean hashedInTransaction = new AtomicBoolean();
		doAnswer(invocation -> {
			hashedInTransaction.compareAndSet(false, inTransaction.get());
			return invocation.callRealMethod();
		}).when(encoder).encode(any());

		service.changePassword(7L, new ChangePasswordRequest(PASSWORD, NEW_PASSWORD), "cookie-value", IP);

		assertThat(encoder.matches(NEW_PASSWORD, user.getPasswordHash())).isTrue();
		assertThat(encoder.matches(PASSWORD, user.getPasswordHash())).isFalse();
		verify(refreshTokens).endOtherSessions(7L, "cookie-value", RevokeReason.PASSWORD_CHANGED);
		assertThat(hashedInTransaction).as("BCrypt must run outside the transaction").isFalse();
	}

	@Test
	void changePasswordWithoutACookiePassesNoCurrentSession() {
		lockableUser(PASSWORD, true);

		service.changePassword(7L, new ChangePasswordRequest(PASSWORD, NEW_PASSWORD), null, IP);

		verify(refreshTokens).endOtherSessions(7L, null, RevokeReason.PASSWORD_CHANGED);
	}

	@Test
	void changePasswordWithAWrongCurrentPasswordIsUnauthorizedAndChangesNothing() {
		User user = lockableUser(PASSWORD, true);
		String before = user.getPasswordHash();

		assertThatExceptionOfType(UnauthorizedException.class)
			.isThrownBy(() -> service.changePassword(7L, new ChangePasswordRequest("Wrong-pass-1", NEW_PASSWORD), null,
					IP))
			.withMessage(AuthService.WRONG_CURRENT_PASSWORD);
		assertThat(user.getPasswordHash()).isEqualTo(before);
		verifyNoInteractions(refreshTokens);
	}

	@Test
	void changePasswordRejectsAWeakNewPasswordBeforeCheckingTheCurrentOne() {
		lockableUser(PASSWORD, true);

		var ex = catchThrowableOfType(RequestValidationException.class,
				() -> service.changePassword(7L, new ChangePasswordRequest(PASSWORD, "short"), null, IP));

		assertThat(ex.getErrors()).extracting(FieldViolation::field).containsOnly("newPassword");
		verify(encoder, never()).matches(any(), any());
	}

	@Test
	void changePasswordRejectsANewPasswordEqualToTheCurrentOne() {
		lockableUser(PASSWORD, true);

		var ex = catchThrowableOfType(RequestValidationException.class,
				() -> service.changePassword(7L, new ChangePasswordRequest(PASSWORD, PASSWORD), null, IP));

		assertThat(ex.getErrors()).containsExactly(new FieldViolation("newPassword", AuthService.SAME_PASSWORD));
	}

	@Test
	void changePasswordForADisabledOrMissingUserIsUnauthorized() {
		lockableUser(PASSWORD, false);

		assertThatExceptionOfType(UnauthorizedException.class)
			.isThrownBy(() -> service.changePassword(7L, new ChangePasswordRequest(PASSWORD, NEW_PASSWORD), null, IP))
			.withMessage(AuthService.SESSION_INVALID);
		assertThatExceptionOfType(UnauthorizedException.class)
			.isThrownBy(() -> service.changePassword(8L, new ChangePasswordRequest(PASSWORD, NEW_PASSWORD), null, IP))
			.withMessage(AuthService.SESSION_INVALID);
	}

	@Test
	void changePasswordSharesTheLoginRateLimit() {
		lockableUser(PASSWORD, true);
		for (int i = 0; i < LoginRateLimiter.MAX_ATTEMPTS; i++) {
			assertThatExceptionOfType(UnauthorizedException.class).isThrownBy(
					() -> service.changePassword(7L, new ChangePasswordRequest("Wrong-pass-1", NEW_PASSWORD), null, IP));
		}

		assertThatExceptionOfType(RateLimitedException.class)
			.isThrownBy(() -> service.changePassword(7L, new ChangePasswordRequest(PASSWORD, NEW_PASSWORD), null, IP));
	}

	@Test
	void changePasswordFailsIfThePasswordChangedWhileTheHashWasComputed() {
		User user = lockableUser(PASSWORD, true);
		// Another request changes the password between the check and the write.
		doAnswer(invocation -> {
			user.changePasswordHash(encoder.encode("Parallel-pass-1"));
			return invocation.callRealMethod();
		}).when(encoder).encode(NEW_PASSWORD);

		assertThatExceptionOfType(UnauthorizedException.class)
			.isThrownBy(() -> service.changePassword(7L, new ChangePasswordRequest(PASSWORD, NEW_PASSWORD), null, IP))
			.withMessage(AuthService.WRONG_CURRENT_PASSWORD);
		assertThat(encoder.matches("Parallel-pass-1", user.getPasswordHash())).isTrue();
		verifyNoInteractions(refreshTokens);
	}

	private User lockableUser(String password, boolean active) {
		User user = existingUser("asha@example.com", password, active);
		when(users.findByIdForUpdate(7L)).thenReturn(Optional.of(user));
		return user;
	}

	private User existingUser(String email, String password, boolean active) {
		var user = withId(new User(email, encoder.encode(password), "Asha Rao", Role.CUSTOMER), 7L);
		if (!active) {
			user.deactivate();
		}
		when(users.findByEmail(email)).thenReturn(Optional.of(user));
		when(users.findById(7L)).thenReturn(Optional.of(user));
		return user;
	}

	private static DataIntegrityViolationException integrityViolation(String constraint) {
		var cause = new ConstraintViolationException("violates " + constraint, new SQLException("23505"), constraint);
		return new DataIntegrityViolationException("could not execute statement", cause);
	}

	private static User withId(User user, Long id) {
		ReflectionTestUtils.setField(user, "id", id);
		return user;
	}

}
