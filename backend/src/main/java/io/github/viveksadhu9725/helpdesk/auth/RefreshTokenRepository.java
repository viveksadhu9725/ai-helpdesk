package io.github.viveksadhu9725.helpdesk.auth;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import jakarta.persistence.LockModeType;

public interface RefreshTokenRepository extends JpaRepository<RefreshToken, Long> {

	/**
	 * Finds a token and locks its row until the transaction ends ({@code SELECT ... FOR UPDATE}).
	 * A second refresh of the same token waits here until the first one has committed, and then
	 * sees that the token was already rotated.
	 */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select t from RefreshToken t where t.tokenHash = :tokenHash")
	Optional<RefreshToken> findByTokenHashForUpdate(String tokenHash);

	/**
	 * Locks the family's tokens that are still usable. Called right before
	 * {@link #revokeActiveInFamily}: if another request is rotating one of them at this moment,
	 * this waits until it commits, so the revoke that follows (a new statement, with a fresh view
	 * of the table) also catches the token that rotation just created.
	 */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select t from RefreshToken t where t.familyId = :familyId and t.revokedAt is null and t.expiresAt > :now")
	List<RefreshToken> lockUsableInFamily(UUID familyId, Instant now);

	/**
	 * Revokes every token of the family that is neither revoked nor expired. Already revoked tokens
	 * keep their original reason, so the history stays readable; expired tokens are useless anyway
	 * and are left to the cleanup job. Clears the persistence context afterwards, because the
	 * update bypasses the entities loaded in it.
	 *
	 * @return how many tokens were revoked
	 */
	@Modifying(flushAutomatically = true, clearAutomatically = true)
	@Query("""
			update RefreshToken t set t.revokedAt = :now, t.revokeReason = :reason
			where t.familyId = :familyId and t.revokedAt is null and t.expiresAt > :now""")
	int revokeActiveInFamily(UUID familyId, Instant now, RevokeReason reason);

	Optional<RefreshToken> findByTokenHash(String tokenHash);

	/**
	 * Locks every token of the user that is still usable, for the same reason as
	 * {@link #lockUsableInFamily}: a refresh that is running right now finishes first, and the
	 * revoke that follows also sees the token it created.
	 */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select t from RefreshToken t where t.user.id = :userId and t.revokedAt is null and t.expiresAt > :now")
	List<RefreshToken> lockUsableForUser(Long userId, Instant now);

	/**
	 * Revokes every usable token of the user except those of {@code keepFamilyId}, which may be
	 * null to revoke all of them. Same rules as {@link #revokeActiveInFamily}.
	 *
	 * @return how many tokens were revoked
	 */
	@Modifying(flushAutomatically = true, clearAutomatically = true)
	@Query("""
			update RefreshToken t set t.revokedAt = :now, t.revokeReason = :reason
			where t.user.id = :userId and t.revokedAt is null and t.expiresAt > :now
			and (:keepFamilyId is null or t.familyId <> :keepFamilyId)""")
	int revokeActiveForUser(Long userId, UUID keepFamilyId, Instant now, RevokeReason reason);

	/** @return how many tokens were deleted */
	@Modifying(flushAutomatically = true, clearAutomatically = true)
	@Query("delete from RefreshToken t where t.expiresAt < :cutoff")
	int deleteExpiredBefore(Instant cutoff);

}
