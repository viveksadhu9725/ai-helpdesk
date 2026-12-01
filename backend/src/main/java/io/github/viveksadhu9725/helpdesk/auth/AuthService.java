package io.github.viveksadhu9725.helpdesk.auth;

import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.viveksadhu9725.helpdesk.auth.dto.AuthResponse;
import io.github.viveksadhu9725.helpdesk.auth.dto.LoginRequest;
import io.github.viveksadhu9725.helpdesk.auth.dto.RegisterRequest;
import io.github.viveksadhu9725.helpdesk.common.error.ConflictException;
import io.github.viveksadhu9725.helpdesk.common.error.FieldViolation;
import io.github.viveksadhu9725.helpdesk.common.error.ForbiddenException;
import io.github.viveksadhu9725.helpdesk.common.error.RateLimitedException;
import io.github.viveksadhu9725.helpdesk.common.error.RequestValidationException;
import io.github.viveksadhu9725.helpdesk.common.error.UnauthorizedException;
import io.github.viveksadhu9725.helpdesk.user.EmailNormalizer;
import io.github.viveksadhu9725.helpdesk.user.PasswordPolicy;
import io.github.viveksadhu9725.helpdesk.user.Role;
import io.github.viveksadhu9725.helpdesk.user.User;
import io.github.viveksadhu9725.helpdesk.user.UserMapper;
import io.github.viveksadhu9725.helpdesk.user.UserRepository;
import io.github.viveksadhu9725.helpdesk.user.dto.UserResponse;

/** Sign-up, login and "who am I". */
@Service
public class AuthService {

	static final String INVALID_CREDENTIALS = "Invalid email or password";

	static final String ACCOUNT_DISABLED = "This account is disabled";

	static final String EMAIL_TAKEN = "An account with this email already exists";

	static final String SESSION_INVALID = "Your session is no longer valid. Please sign in again.";

	static final String TOO_MANY_ATTEMPTS = "Too many login attempts. Please wait and try again.";

	private static final Logger log = LoggerFactory.getLogger(AuthService.class);

	private final UserRepository users;

	private final PasswordEncoder passwordEncoder;

	private final PasswordPolicy passwordPolicy;

	private final JwtService jwtService;

	private final LoginRateLimiter rateLimiter;

	private final Clock clock;

	/**
	 * A real BCrypt hash of a random value, made with the same encoder and strength as user
	 * passwords. Logins for unknown emails are checked against it, so they take as long as logins
	 * for existing accounts. It can never match: nobody knows the random value.
	 */
	private final String dummyHash;

	public AuthService(UserRepository users, PasswordEncoder passwordEncoder, PasswordPolicy passwordPolicy,
			JwtService jwtService, LoginRateLimiter rateLimiter, Clock clock) {
		this.users = users;
		this.passwordEncoder = passwordEncoder;
		this.passwordPolicy = passwordPolicy;
		this.jwtService = jwtService;
		this.rateLimiter = rateLimiter;
		this.clock = clock;
		this.dummyHash = passwordEncoder.encode(UUID.randomUUID().toString());
	}

	/**
	 * Creates an active CUSTOMER account and signs it in. Agents and admins are never created here.
	 *
	 * @throws RequestValidationException if the password breaks the {@link PasswordPolicy}
	 * @throws ConflictException if the (normalized) email is already registered
	 */
	@Transactional
	public AuthResponse register(RegisterRequest request) {
		List<FieldViolation> passwordErrors = passwordPolicy.violations(request.password())
			.stream()
			.map(message -> new FieldViolation("password", message))
			.toList();
		if (!passwordErrors.isEmpty()) {
			throw new RequestValidationException(passwordErrors);
		}
		String email = EmailNormalizer.normalize(request.email());
		if (users.existsByEmail(email)) {
			throw new ConflictException(EMAIL_TAKEN);
		}
		User user;
		try {
			// saveAndFlush so a parallel sign-up with the same email fails here, inside the try.
			user = users.saveAndFlush(
					new User(email, passwordEncoder.encode(request.password()), request.fullName(), Role.CUSTOMER));
		}
		catch (DataIntegrityViolationException ex) {
			throw new ConflictException(EMAIL_TAKEN);
		}
		log.info("Registered customer {}", user.getId());
		return AuthResponse.of(jwtService.issueAccessToken(user), UserMapper.toResponse(user));
	}

	/**
	 * Checks the email and password and returns a new access token.
	 *
	 * <p>Rules, in order:
	 * <ol>
	 * <li>more than {@value LoginRateLimiter#MAX_ATTEMPTS} attempts in a minute for this address
	 * and email: 429, before anything else is looked at;</li>
	 * <li>unknown email or wrong password: 401 with the same message in both cases, and an unknown
	 * email still costs one BCrypt check, so neither the answer nor its timing tells an attacker
	 * which emails have accounts;</li>
	 * <li>right password but disabled account: 403. Only someone who knows the password learns
	 * that the account exists;</li>
	 * <li>otherwise the login time is recorded and a token is issued.</li>
	 * </ol>
	 *
	 * @param clientIp the caller's address, part of the rate-limit key
	 */
	@Transactional
	public AuthResponse login(LoginRequest request, String clientIp) {
		String email = EmailNormalizer.normalize(request.email());
		LoginRateLimiter.Decision decision = rateLimiter.tryAcquire(clientIp, email);
		if (!decision.allowed()) {
			log.warn("Login rate limit reached for {} from {}", email, clientIp);
			throw new RateLimitedException(TOO_MANY_ATTEMPTS, decision.retryAfter());
		}
		Optional<User> found = users.findByEmail(email);
		if (found.isEmpty()) {
			passwordEncoder.matches(request.password(), dummyHash);
			throw new UnauthorizedException(INVALID_CREDENTIALS);
		}
		User user = found.get();
		if (!passwordEncoder.matches(request.password(), user.getPasswordHash())) {
			throw new UnauthorizedException(INVALID_CREDENTIALS);
		}
		if (!user.isActive()) {
			throw new ForbiddenException(ACCOUNT_DISABLED);
		}
		user.recordLogin(clock.instant());
		return AuthResponse.of(jwtService.issueAccessToken(user), UserMapper.toResponse(user));
	}

	/**
	 * Loads the signed-in user fresh from the database, so a deleted or disabled account is
	 * noticed even while its token is still valid.
	 *
	 * @param subject the token's {@code sub} claim, the user id
	 * @throws UnauthorizedException if the user no longer exists or is disabled
	 */
	@Transactional(readOnly = true)
	public UserResponse currentUser(String subject) {
		return parseId(subject).flatMap(users::findById)
			.filter(User::isActive)
			.map(UserMapper::toResponse)
			.orElseThrow(() -> new UnauthorizedException(SESSION_INVALID));
	}

	private static Optional<Long> parseId(String subject) {
		try {
			return Optional.of(Long.valueOf(subject));
		}
		catch (NumberFormatException ex) {
			return Optional.empty();
		}
	}

}
