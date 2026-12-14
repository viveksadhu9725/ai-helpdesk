package io.github.viveksadhu9725.helpdesk.auth;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;

import io.github.viveksadhu9725.helpdesk.auth.dto.AuthResponse;
import io.github.viveksadhu9725.helpdesk.auth.dto.ChangePasswordRequest;
import io.github.viveksadhu9725.helpdesk.auth.dto.LoginRequest;
import io.github.viveksadhu9725.helpdesk.auth.dto.RegisterRequest;
import io.github.viveksadhu9725.helpdesk.common.error.ConflictException;
import io.github.viveksadhu9725.helpdesk.common.error.FieldViolation;
import io.github.viveksadhu9725.helpdesk.common.error.ForbiddenException;
import io.github.viveksadhu9725.helpdesk.common.error.RateLimitedException;
import io.github.viveksadhu9725.helpdesk.common.error.RequestValidationException;
import io.github.viveksadhu9725.helpdesk.common.error.UnauthorizedException;
import io.github.viveksadhu9725.helpdesk.common.persistence.ConstraintViolations;
import io.github.viveksadhu9725.helpdesk.user.EmailNormalizer;
import io.github.viveksadhu9725.helpdesk.user.PasswordPolicy;
import io.github.viveksadhu9725.helpdesk.user.Role;
import io.github.viveksadhu9725.helpdesk.user.SharedAccounts;
import io.github.viveksadhu9725.helpdesk.user.User;
import io.github.viveksadhu9725.helpdesk.user.UserMapper;
import io.github.viveksadhu9725.helpdesk.user.UserRepository;
import io.github.viveksadhu9725.helpdesk.user.dto.UserResponse;

/** Sign-up, login, refresh, logout and "who am I". */
@Service
public class AuthService {

	static final String INVALID_CREDENTIALS = "Invalid email or password";

	static final String ACCOUNT_DISABLED = "This account is disabled";

	static final String EMAIL_TAKEN = "An account with this email already exists";

	static final String SESSION_INVALID = "Your session is no longer valid. Please sign in again.";

	static final String TOO_MANY_ATTEMPTS = "Too many login attempts. Please wait and try again.";

	static final String WRONG_CURRENT_PASSWORD = "Current password is incorrect";

	static final String SAME_PASSWORD = "New password must be different from the current password.";

	static final String SHARED_ACCOUNT = "This is a shared demo account, so its password is fixed and stays "
			+ "the same for everyone who tries the demo. Sign up for an account of your own to change a password.";

	/** Name of the unique constraint on {@code users.email} (migration V2). */
	private static final String EMAIL_UNIQUE_CONSTRAINT = "users_email_key";

	private static final Logger log = LoggerFactory.getLogger(AuthService.class);

	private final UserRepository users;

	private final PasswordEncoder passwordEncoder;

	private final PasswordPolicy passwordPolicy;

	private final JwtService jwtService;

	private final LoginRateLimiter rateLimiter;

	private final Clock clock;

	private final TransactionOperations transactions;

	private final RefreshTokenService refreshTokens;

	private final SharedAccounts sharedAccounts;

	/**
	 * A real BCrypt hash of a random value, made with the same encoder and strength as user
	 * passwords. Logins for unknown emails are checked against it, so they take as long as logins
	 * for existing accounts. It can never match: nobody knows the random value.
	 */
	private final String dummyHash;

	public AuthService(UserRepository users, PasswordEncoder passwordEncoder, PasswordPolicy passwordPolicy,
			JwtService jwtService, LoginRateLimiter rateLimiter, Clock clock, TransactionOperations transactions,
			RefreshTokenService refreshTokens, SharedAccounts sharedAccounts) {
		this.users = users;
		this.passwordEncoder = passwordEncoder;
		this.passwordPolicy = passwordPolicy;
		this.jwtService = jwtService;
		this.rateLimiter = rateLimiter;
		this.clock = clock;
		this.transactions = transactions;
		this.refreshTokens = refreshTokens;
		this.sharedAccounts = sharedAccounts;
		this.dummyHash = passwordEncoder.encode(UUID.randomUUID().toString());
	}

	/**
	 * Creates an active CUSTOMER account and signs it in: an access token plus the first refresh
	 * token of a new session. Agents and admins are never created here.
	 *
	 * @throws RequestValidationException if the password breaks the {@link PasswordPolicy}
	 * @throws ConflictException if the (normalized) email is already registered
	 */
	// No surrounding transaction, like login: the one write is a single atomic insert, and the
	// BCrypt hash should not be computed while holding a database connection.
	public AuthSession register(RegisterRequest request) {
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
			if (ConstraintViolations.violates(ex, EMAIL_UNIQUE_CONSTRAINT)) {
				throw new ConflictException(EMAIL_TAKEN);
			}
			// Any other constraint means a bug, not a user mistake: let it become a logged 500.
			throw ex;
		}
		log.info("Registered customer {}", user.getId());
		return startSession(user);
	}

	/**
	 * Checks the email and password and returns a new access token and the first refresh token of
	 * a new session.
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
	 * <li>otherwise the login time is recorded and the tokens are issued.</li>
	 * </ol>
	 *
	 * <p>Not {@code @Transactional} on purpose: a BCrypt check takes a few hundred milliseconds,
	 * and a transaction would hold a pooled database connection for all of it, so a burst of
	 * logins could starve every other request. The lookup runs in the repository's own short
	 * read transaction, and only the login time is written in a transaction of its own.
	 *
	 * @param clientIp the caller's address, part of the rate-limit key
	 */
	public AuthSession login(LoginRequest request, String clientIp) {
		String email = EmailNormalizer.normalize(request.email());
		LoginRateLimiter.Decision decision = rateLimiter.tryAcquire(clientIp, email);
		if (!decision.allowed()) {
			if (decision.firstRejection()) {
				// Once per window, and without the email: it is personal data and client input.
				log.warn("Login rate limit reached for a client at {}", clientIp);
			}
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
		Instant now = clock.instant();
		recordLogin(user.getId(), now);
		// The write ran on its own copy of the user; this one becomes the response.
		user.recordLogin(now);
		return startSession(user);
	}

	/**
	 * Swaps a refresh token for a new access token and the next refresh token. The rules (rotation,
	 * reuse detection, disabled users) are in {@link RefreshTokenService#rotate}.
	 *
	 * <p>One transaction around both steps, so that a failure while building the response rolls
	 * the rotation back and the client's cookie stays usable. {@code noRollbackFor} must match the
	 * one on {@code rotate}: the inner method joins this transaction, and a rollback here would
	 * undo the revocations it made before refusing the token.
	 *
	 * @throws UnauthorizedException "Session expired, please sign in again" in every failure case
	 */
	@Transactional(noRollbackFor = UnauthorizedException.class)
	public AuthSession refresh(String rawRefreshToken) {
		RefreshTokenService.Rotation rotation = refreshTokens.rotate(rawRefreshToken);
		User user = rotation.user();
		return new AuthSession(AuthResponse.of(jwtService.issueAccessToken(user), UserMapper.toResponse(user)),
				rotation.token());
	}

	/**
	 * Ends the session of the given refresh token. Never fails for a missing or unknown token. The
	 * access token the client holds stays valid until it expires (at most 15 minutes), which is why
	 * the client must also forget it.
	 */
	public void logout(String rawRefreshToken) {
		refreshTokens.logout(rawRefreshToken);
	}

	/**
	 * Changes the signed-in user's password and ends their other sessions.
	 *
	 * <p>Rules, in order:
	 * <ol>
	 * <li>the new password breaks the {@link PasswordPolicy} or equals the current one: 400 with a
	 * {@code newPassword} field error. Checked first because it costs nothing and reveals nothing;</li>
	 * <li>the account no longer exists or is disabled: 401, like {@link #currentUser};</li>
	 * <li>the account is a shared one ({@link SharedAccounts}): 403. Its password is published, so
	 * changing it would take the demo away from every other visitor;</li>
	 * <li>more than {@value LoginRateLimiter#MAX_ATTEMPTS} attempts in a minute: 429. It shares the
	 * login limiter, because someone holding a stolen access token could otherwise use this
	 * endpoint to guess the password;</li>
	 * <li>wrong current password: 401;</li>
	 * <li>otherwise the new hash is stored and every other session of the user ends
	 * ({@code PASSWORD_CHANGED}). The session of {@code rawRefreshToken} stays signed in; without a
	 * usable refresh token every session ends. Access tokens already issued stay valid until they
	 * expire.</li>
	 * </ol>
	 *
	 * <p>Like login, the BCrypt work happens outside any transaction (D16). The short write
	 * transaction locks the user's row and checks that the hash is still the one the current
	 * password was verified against, so two parallel changes can't both win.
	 *
	 * @param rawRefreshToken the caller's refresh-token cookie, or null
	 * @param clientIp the caller's address, part of the rate-limit key
	 */
	public void changePassword(long userId, ChangePasswordRequest request, String rawRefreshToken, String clientIp) {
		List<FieldViolation> errors = new ArrayList<>(passwordPolicy.violations(request.newPassword())
			.stream()
			.map(message -> new FieldViolation("newPassword", message))
			.toList());
		if (request.newPassword() != null && request.newPassword().equals(request.currentPassword())) {
			errors.add(new FieldViolation("newPassword", SAME_PASSWORD));
		}
		if (!errors.isEmpty()) {
			throw new RequestValidationException(errors);
		}
		User user = users.findById(userId)
			.filter(User::isActive)
			.orElseThrow(() -> new UnauthorizedException(SESSION_INVALID));
		if (sharedAccounts.isShared(user.getEmail())) {
			// Before the rate limiter and before any BCrypt work: the answer does not depend on the
			// passwords sent, and it tells the caller nothing they could not read in the README.
			log.info("Password change refused for user {}: the account is shared", userId);
			throw new ForbiddenException(SHARED_ACCOUNT);
		}
		LoginRateLimiter.Decision decision = rateLimiter.tryAcquire(clientIp, user.getEmail());
		if (!decision.allowed()) {
			if (decision.firstRejection()) {
				log.warn("Password change rate limit reached for user {} from {}", userId, clientIp);
			}
			throw new RateLimitedException(TOO_MANY_ATTEMPTS, decision.retryAfter());
		}
		String verifiedHash = user.getPasswordHash();
		if (!passwordEncoder.matches(request.currentPassword(), verifiedHash)) {
			log.info("Password change refused for user {}: wrong current password", userId);
			throw new UnauthorizedException(WRONG_CURRENT_PASSWORD);
		}
		String newHash = passwordEncoder.encode(request.newPassword());
		int revoked = transactions.execute(status -> {
			User locked = users.findByIdForUpdate(userId)
				.filter(User::isActive)
				.orElseThrow(() -> new UnauthorizedException(SESSION_INVALID));
			if (!locked.getPasswordHash().equals(verifiedHash)) {
				// Changed by a parallel request since we checked it: the current password we
				// verified is not the current password any more.
				log.info("Password change refused for user {}: changed by a parallel request", userId);
				throw new UnauthorizedException(WRONG_CURRENT_PASSWORD);
			}
			locked.changePasswordHash(newHash);
			return refreshTokens.endOtherSessions(userId, rawRefreshToken, RevokeReason.PASSWORD_CHANGED);
		});
		log.info("User {} changed their password; revoked {} refresh token(s) of other sessions", userId, revoked);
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

	private AuthSession startSession(User user) {
		AuthResponse response = AuthResponse.of(jwtService.issueAccessToken(user), UserMapper.toResponse(user));
		return new AuthSession(response, refreshTokens.issue(user));
	}

	private void recordLogin(Long userId, Instant at) {
		transactions.executeWithoutResult(status -> users.findById(userId).ifPresent(user -> user.recordLogin(at)));
	}

	private static Optional<Long> parseId(String subject) {
		try {
			return Optional.of(Long.valueOf(subject));
		}
		catch (NumberFormatException ex) {
			// Only this server signs tokens, and it always uses the numeric id. A signed token with
			// anything else points to a bug or a leaked signing key, so it is worth a warning.
			log.warn("Rejected a validly signed token whose subject is not a user id");
			return Optional.empty();
		}
	}

}
