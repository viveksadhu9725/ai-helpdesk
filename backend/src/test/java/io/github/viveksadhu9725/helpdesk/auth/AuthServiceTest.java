package io.github.viveksadhu9725.helpdesk.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import io.github.viveksadhu9725.helpdesk.MutableClock;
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

	private AuthService service;

	@BeforeEach
	void setUp() {
		service = new AuthService(users, encoder, new PasswordPolicy(), jwtService, new LoginRateLimiter(clock), clock);
		when(users.saveAndFlush(any(User.class))).thenAnswer(invocation -> withId(invocation.getArgument(0), 7L));
	}

	@Test
	void registerCreatesACustomerWithNormalizedEmailAndHashedPassword() {
		var response = service.register(new RegisterRequest(" Asha@Example.COM ", PASSWORD, "Asha Rao"));

		verify(users).saveAndFlush(argThat(user -> user.getEmail().equals("asha@example.com")
				&& user.getRole() == Role.CUSTOMER && user.isActive() && user.getFullName().equals("Asha Rao")
				&& encoder.matches(PASSWORD, user.getPasswordHash())));
		assertThat(response.user().id()).isEqualTo(7L);
		assertThat(response.user().email()).isEqualTo("asha@example.com");
		assertThat(response.user().role()).isEqualTo(Role.CUSTOMER);
	}

	@Test
	void registerReturnsABearerTokenForTheNewUser() {
		var response = service.register(new RegisterRequest("asha@example.com", PASSWORD, "Asha Rao"));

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
		when(users.saveAndFlush(any(User.class))).thenThrow(new DataIntegrityViolationException("users_email_key"));

		assertThatExceptionOfType(ConflictException.class)
			.isThrownBy(() -> service.register(new RegisterRequest("asha@example.com", PASSWORD, "Asha Rao")));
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

		var response = service.login(new LoginRequest(" ASHA@example.com", PASSWORD), IP);

		assertThat(response.user().id()).isEqualTo(7L);
		assertThat(response.accessToken()).isNotBlank();
		assertThat(user.getLastLoginAt()).isEqualTo(NOW);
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

	private User existingUser(String email, String password, boolean active) {
		var user = withId(new User(email, encoder.encode(password), "Asha Rao", Role.CUSTOMER), 7L);
		if (!active) {
			user.deactivate();
		}
		when(users.findByEmail(email)).thenReturn(Optional.of(user));
		return user;
	}

	private static User withId(User user, Long id) {
		ReflectionTestUtils.setField(user, "id", id);
		return user;
	}

}
