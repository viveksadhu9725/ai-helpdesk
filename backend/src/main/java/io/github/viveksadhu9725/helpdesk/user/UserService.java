package io.github.viveksadhu9725.helpdesk.user;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.PredicateSpecification;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.viveksadhu9725.helpdesk.auth.RefreshTokenService;
import io.github.viveksadhu9725.helpdesk.auth.RevokeReason;
import io.github.viveksadhu9725.helpdesk.common.error.ConflictException;
import io.github.viveksadhu9725.helpdesk.common.error.FieldViolation;
import io.github.viveksadhu9725.helpdesk.common.error.NotFoundException;
import io.github.viveksadhu9725.helpdesk.common.error.RequestValidationException;
import io.github.viveksadhu9725.helpdesk.common.persistence.ConstraintViolations;
import io.github.viveksadhu9725.helpdesk.common.web.PageResponse;
import io.github.viveksadhu9725.helpdesk.user.dto.CreateUserRequest;
import io.github.viveksadhu9725.helpdesk.user.dto.UpdateUserRequest;
import io.github.viveksadhu9725.helpdesk.user.dto.UserResponse;

/**
 * User administration: list, view, create and change users. Only admins reach these methods (see
 * {@link UserController}); the rules that keep the system usable are enforced here.
 */
@Service
public class UserService {

	static final String USER_NOT_FOUND = "User not found";

	static final String EMAIL_TAKEN = "An account with this email already exists";

	static final String LAST_ADMIN = "This is the last active admin. Make another user an active admin first.";

	static final String CANNOT_CHANGE_SELF = "You can't change your own role or deactivate your own account. "
			+ "Ask another admin to do it.";

	/** Name of the unique constraint on {@code users.email} (migration V2). */
	private static final String EMAIL_UNIQUE_CONSTRAINT = "users_email_key";

	private static final Logger log = LoggerFactory.getLogger(UserService.class);

	private final UserRepository users;

	private final PasswordEncoder passwordEncoder;

	private final PasswordPolicy passwordPolicy;

	private final RefreshTokenService refreshTokens;

	public UserService(UserRepository users, PasswordEncoder passwordEncoder, PasswordPolicy passwordPolicy,
			RefreshTokenService refreshTokens) {
		this.users = users;
		this.passwordEncoder = passwordEncoder;
		this.passwordPolicy = passwordPolicy;
		this.refreshTokens = refreshTokens;
	}

	/**
	 * One page of users matching every given filter. Null filters (and a blank {@code q}) are
	 * ignored.
	 *
	 * @param q text the email or full name must contain, ignoring case
	 */
	@Transactional(readOnly = true)
	public PageResponse<UserResponse> list(Role role, Boolean active, String q, Pageable pageable) {
		List<PredicateSpecification<User>> filters = new ArrayList<>();
		if (role != null) {
			filters.add(UserSpecifications.hasRole(role));
		}
		if (active != null) {
			filters.add(UserSpecifications.isActive(active));
		}
		if (q != null && !q.isBlank()) {
			filters.add(UserSpecifications.emailOrNameContains(q.strip()));
		}
		Specification<User> where = Specification.where(PredicateSpecification.allOf(filters));
		return PageResponse.from(users.findAll(where, pageable), UserMapper::toResponse);
	}

	/** @throws NotFoundException if there is no such user */
	@Transactional(readOnly = true)
	public UserResponse get(long id) {
		return users.findById(id).map(UserMapper::toResponse).orElseThrow(UserService::notFound);
	}

	/**
	 * Creates an active user with any role. The user signs in with the given password; no session
	 * is started here.
	 *
	 * <p>Not {@code @Transactional}, like sign-up (see {@code AuthService.register}): the BCrypt
	 * hash is computed before any database connection is taken, and the one write is a single
	 * atomic insert.
	 *
	 * @throws RequestValidationException if the password breaks the {@link PasswordPolicy}
	 * @throws ConflictException if the (normalized) email is already registered
	 */
	public UserResponse create(CreateUserRequest request) {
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
			// saveAndFlush so a parallel insert of the same email fails here, inside the try.
			user = users.saveAndFlush(
					new User(email, passwordEncoder.encode(request.password()), request.fullName(), request.role()));
		}
		catch (DataIntegrityViolationException ex) {
			if (ConstraintViolations.violates(ex, EMAIL_UNIQUE_CONSTRAINT)) {
				throw new ConflictException(EMAIL_TAKEN);
			}
			throw ex;
		}
		log.info("Created user {} with role {}", user.getId(), user.getRole());
		return UserMapper.toResponse(user);
	}

	/**
	 * Changes the full name, role and/or active flag; null fields stay as they are.
	 *
	 * <p>Rules:
	 * <ul>
	 * <li>An admin can't change their own role or deactivate themselves (409), so nobody locks
	 * themselves out by accident. Changing their own name is fine.</li>
	 * <li>The last active admin can't be demoted or deactivated (409). With the rule above this
	 * only happens when two admins act at the same moment, or when the acting admin was demoted a
	 * moment ago and still holds an access token that says ADMIN.</li>
	 * <li>Deactivating a user ends all their sessions ({@code USER_DISABLED}); changing their role
	 * does too ({@code ROLE_CHANGED}), so their next token carries the new role. Access tokens
	 * already issued stay valid until they expire (at most 15 minutes).</li>
	 * </ul>
	 *
	 * <p>Concurrency: when the role or active flag is part of the request, every active admin row
	 * is locked first (always in id order), then the user's row. Two changes that could each remove
	 * an admin therefore run one after the other, and the second one counts the admins after the
	 * first has committed. Name-only changes skip the admin lock.
	 *
	 * @param actorId the id of the admin making the change
	 * @throws NotFoundException if there is no such user
	 * @throws ConflictException if a rule above is broken
	 */
	@Transactional
	public UserResponse update(long actorId, long id, UpdateUserRequest request) {
		boolean touchesAccess = request.role() != null || request.active() != null;
		List<User> activeAdmins = touchesAccess ? users.lockActiveByRole(Role.ADMIN) : List.of();
		User user = users.findByIdForUpdate(id).orElseThrow(UserService::notFound);

		boolean roleChanges = request.role() != null && request.role() != user.getRole();
		boolean deactivates = Boolean.FALSE.equals(request.active()) && user.isActive();
		boolean reactivates = Boolean.TRUE.equals(request.active()) && !user.isActive();

		if (user.getId() == actorId && (roleChanges || deactivates)) {
			throw new ConflictException(CANNOT_CHANGE_SELF);
		}
		boolean losesAdmin = user.getRole() == Role.ADMIN && user.isActive()
				&& (deactivates || (roleChanges && request.role() != Role.ADMIN));
		boolean anotherAdminRemains = activeAdmins.stream()
			.anyMatch(admin -> !Objects.equals(admin.getId(), user.getId()));
		if (losesAdmin && !anotherAdminRemains) {
			throw new ConflictException(LAST_ADMIN);
		}

		if (request.fullName() != null) {
			user.changeFullName(request.fullName());
		}
		if (roleChanges) {
			user.changeRole(request.role());
		}
		if (deactivates) {
			user.deactivate();
		}
		if (reactivates) {
			user.activate();
		}
		// Map before ending the sessions: the revoke is a bulk update that flushes these changes
		// and then clears the persistence context, which detaches the user.
		UserResponse response = UserMapper.toResponse(user);
		if (deactivates) {
			int revoked = refreshTokens.endAllSessions(user.getId(), RevokeReason.USER_DISABLED);
			log.info("Admin {} deactivated user {}; revoked {} refresh token(s)", actorId, user.getId(), revoked);
		}
		else if (roleChanges) {
			int revoked = refreshTokens.endAllSessions(user.getId(), RevokeReason.ROLE_CHANGED);
			log.info("Admin {} changed the role of user {} to {}; revoked {} refresh token(s)", actorId, user.getId(),
					request.role(), revoked);
		}
		if (reactivates) {
			log.info("Admin {} reactivated user {}", actorId, user.getId());
		}
		return response;
	}

	private static NotFoundException notFound() {
		return new NotFoundException(USER_NOT_FOUND);
	}

}
