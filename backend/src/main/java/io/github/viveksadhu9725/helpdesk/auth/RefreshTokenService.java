package io.github.viveksadhu9725.helpdesk.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.viveksadhu9725.helpdesk.common.error.UnauthorizedException;
import io.github.viveksadhu9725.helpdesk.user.User;

/**
 * Issues, rotates and revokes refresh tokens.
 *
 * <p>A raw token is 32 random bytes (256 bits) from {@link SecureRandom}, written as base64url
 * without padding (43 characters). Only its SHA-256 hash is stored, and the raw value is never
 * logged. A plain fast hash is enough here, unlike for passwords: the value is random and far too
 * long to guess, so there is nothing for a slow hash to protect.
 */
@Service
public class RefreshTokenService {

	/** Every refresh failure gets this message, so a caller can't learn why a token was refused. */
	static final String SESSION_EXPIRED = "Session expired, please sign in again";

	/** Expired tokens are kept one more day, so a late reuse attempt still shows up in the table. */
	static final Duration CLEANUP_DELAY = Duration.ofDays(1);

	private static final int TOKEN_BYTES = 32;

	private static final Logger log = LoggerFactory.getLogger(RefreshTokenService.class);

	private final SecureRandom random = new SecureRandom();

	private final RefreshTokenRepository tokens;

	private final RefreshTokenProperties properties;

	private final Clock clock;

	public RefreshTokenService(RefreshTokenRepository tokens, RefreshTokenProperties properties, Clock clock) {
		this.tokens = tokens;
		this.properties = properties;
		this.clock = clock;
	}

	/** Starts a new family for a fresh login or sign-up and returns its first token. */
	@Transactional
	public IssuedRefreshToken issue(User user) {
		return create(user, UUID.randomUUID(), clock.instant()).issued();
	}

	/**
	 * Swaps a valid refresh token for the next one in its family.
	 *
	 * <p>The token's row is locked first, so two refreshes of the same token run one after the
	 * other: the second one finds the token already rotated. Then:
	 * <ul>
	 * <li>unknown, expired, or revoked by logout / reuse detection / a disabled user: 401;</li>
	 * <li>already rotated, less than the grace period ago: 401, nothing else. This is the normal
	 * race of two browser tabs refreshing at the same moment; the other tab got the new token;</li>
	 * <li>already rotated, longer ago: someone kept a copy of an old token. Every token of the
	 * family is revoked ({@code REUSE_DETECTED}), so the thief and the real user are both signed
	 * out and the real user signs in again with their password: 401;</li>
	 * <li>the user is disabled: the family is revoked ({@code USER_DISABLED}): 401;</li>
	 * <li>otherwise the token is marked {@code ROTATED}, linked to a new token with a full
	 * lifetime, and the new token is returned.</li>
	 * </ul>
	 *
	 * <p>{@code noRollbackFor}: the revocations above must be committed even though the method
	 * then throws. By default Spring rolls back on any runtime exception, which would quietly
	 * undo the reuse detection.
	 *
	 * @throws UnauthorizedException with the same message in every failure case
	 */
	@Transactional(noRollbackFor = UnauthorizedException.class)
	public Rotation rotate(String rawToken) {
		if (rawToken == null || rawToken.isBlank()) {
			throw sessionExpired();
		}
		RefreshToken current = tokens.findByTokenHashForUpdate(hash(rawToken)).orElseThrow(this::sessionExpired);
		Instant now = clock.instant();
		if (current.isRevoked()) {
			if (isReuse(current, now)) {
				revokeForReuse(current, now);
			}
			else {
				log.debug("Refused refresh token of family {} ({})", current.getFamilyId(), current.getRevokeReason());
			}
			throw sessionExpired();
		}
		if (current.isExpiredAt(now)) {
			throw sessionExpired();
		}
		User user = current.getUser();
		if (!user.isActive()) {
			int revoked = revokeFamily(current.getFamilyId(), now, RevokeReason.USER_DISABLED);
			log.info("Refresh refused for disabled user {}; revoked {} token(s) of family {}", user.getId(), revoked,
					current.getFamilyId());
			throw sessionExpired();
		}
		Created next = create(user, current.getFamilyId(), now);
		current.rotateTo(next.entity(), now);
		return new Rotation(user, next.issued());
	}

	/**
	 * Ends the session the token belongs to: every token of its family is revoked
	 * ({@code LOGOUT}), so the same login can't be refreshed from another tab either. A missing,
	 * unknown or already revoked token is not an error: the caller is signed out either way.
	 *
	 * <p>A token that was rotated longer ago than the grace period is reuse, exactly as in
	 * {@link #rotate}: the family is revoked as {@code REUSE_DETECTED}, so a thief's logout shows up
	 * as what it is instead of as an ordinary logout. Within the grace period it is a normal
	 * logout from a tab that has not seen the newest cookie yet.
	 */
	@Transactional
	public void logout(String rawToken) {
		if (rawToken == null || rawToken.isBlank()) {
			return;
		}
		tokens.findByTokenHashForUpdate(hash(rawToken)).ifPresent(token -> {
			Instant now = clock.instant();
			if (isReuse(token, now)) {
				revokeForReuse(token, now);
			}
			else if (!token.isRevoked() || token.getRevokeReason() == RevokeReason.ROTATED) {
				Long userId = token.getUser().getId();
				int revoked = revokeFamily(token.getFamilyId(), now, RevokeReason.LOGOUT);
				log.info("User {} logged out; revoked {} refresh token(s)", userId, revoked);
			}
		});
	}

	/**
	 * Ends every session of the user: all their usable refresh tokens are revoked with the given
	 * reason. Used when an admin disables a user or changes their role. Access tokens the user
	 * already holds stay valid until they expire (at most 15 minutes).
	 *
	 * <p>Joins the caller's transaction, so the revocation commits or rolls back together with the
	 * change that caused it.
	 *
	 * @return how many tokens were revoked
	 */
	@Transactional
	public int endAllSessions(Long userId, RevokeReason reason) {
		return revokeForUser(userId, null, reason);
	}

	/**
	 * Ends every session of the user except the one the given refresh token belongs to, so the
	 * device the user is working on stays signed in. Without a usable token of this user (no
	 * cookie, unknown, expired, revoked, or someone else's) there is no current session to keep,
	 * and every session ends.
	 *
	 * @return how many tokens were revoked
	 */
	@Transactional
	public int endOtherSessions(Long userId, String rawCurrentToken, RevokeReason reason) {
		Instant now = clock.instant();
		UUID keep = null;
		if (rawCurrentToken != null && !rawCurrentToken.isBlank()) {
			keep = tokens.findByTokenHash(hash(rawCurrentToken))
				.filter(token -> userId.equals(token.getUser().getId()))
				.filter(token -> !token.isRevoked() && !token.isExpiredAt(now))
				.map(RefreshToken::getFamilyId)
				.orElse(null);
		}
		return revokeForUser(userId, keep, reason);
	}

	/**
	 * Lock first, then revoke, as in {@link #revokeFamily}: a refresh of this user that is running
	 * right now finishes first, and the update then also revokes the token it created.
	 */
	private int revokeForUser(Long userId, UUID keepFamilyId, RevokeReason reason) {
		Instant now = clock.instant();
		tokens.lockUsableForUser(userId, now);
		return tokens.revokeActiveForUser(userId, keepFamilyId, now, reason);
	}

	/**
	 * Deletes tokens that expired more than {@link #CLEANUP_DELAY} ago.
	 *
	 * @return how many were deleted
	 */
	@Transactional
	public int deleteExpired() {
		return tokens.deleteExpiredBefore(clock.instant().minus(CLEANUP_DELAY));
	}

	/** SHA-256 of the raw token as lowercase hex, the only form that is stored. */
	static String hash(String rawToken) {
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256").digest(rawToken.getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(digest);
		}
		catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException("Every Java runtime must support SHA-256", ex);
		}
	}

	private Created create(User user, UUID familyId, Instant now) {
		byte[] bytes = new byte[TOKEN_BYTES];
		random.nextBytes(bytes);
		String value = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
		Instant expiresAt = now.plus(properties.ttl());
		RefreshToken entity = tokens.save(new RefreshToken(user, hash(value), familyId, expiresAt, now));
		return new Created(entity, new IssuedRefreshToken(value, expiresAt));
	}

	/** A token that was rotated longer ago than the grace period: someone kept a copy. */
	private boolean isReuse(RefreshToken token, Instant now) {
		return token.getRevokeReason() == RevokeReason.ROTATED
				&& !now.isBefore(token.getRevokedAt().plus(properties.reuseGracePeriod()));
	}

	/**
	 * Revokes the family and logs a warning, but only when something was still usable: a browser
	 * that keeps sending a dead cookie must not raise a new theft alarm on every page load.
	 */
	private void revokeForReuse(RefreshToken token, Instant now) {
		Long userId = token.getUser().getId();
		int revoked = revokeFamily(token.getFamilyId(), now, RevokeReason.REUSE_DETECTED);
		if (revoked > 0) {
			log.warn("Refresh token reuse detected for user {}; revoked {} token(s) of family {}", userId, revoked,
					token.getFamilyId());
		}
		else {
			log.debug("Reused refresh token of family {}, which was already revoked", token.getFamilyId());
		}
	}

	/**
	 * Locks the family's usable tokens first, then revokes them. If another request is rotating a
	 * token of this family right now, the lock waits for it, and the update (a new statement)
	 * then also sees and revokes the token that request just created.
	 */
	private int revokeFamily(UUID familyId, Instant now, RevokeReason reason) {
		tokens.lockUsableInFamily(familyId, now);
		return tokens.revokeActiveInFamily(familyId, now, reason);
	}

	private UnauthorizedException sessionExpired() {
		return new UnauthorizedException(SESSION_EXPIRED);
	}

	private record Created(RefreshToken entity, IssuedRefreshToken issued) {
	}

	/**
	 * A new refresh token for the client.
	 *
	 * @param value the raw token, sent to the client once and never stored
	 * @param expiresAt when the server stops accepting it
	 */
	public record IssuedRefreshToken(String value, Instant expiresAt) {

		/** The value is a credential, so it never appears in logs. */
		@Override
		public String toString() {
			return "IssuedRefreshToken[expiresAt=" + expiresAt + "]";
		}

	}

	/** The result of a successful refresh: who it is for and their next refresh token. */
	public record Rotation(User user, IssuedRefreshToken token) {
	}

}
