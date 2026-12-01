package io.github.viveksadhu9725.helpdesk.auth;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import io.github.viveksadhu9725.helpdesk.user.User;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

/**
 * One refresh token, stored only as the SHA-256 hash of its value. The raw value exists only in
 * the user's cookie.
 *
 * <p>Not an {@code AuditedEntity}: the table has no {@code updated_at}, and {@code created_at} is
 * passed in from the service's clock so it matches {@code expires_at} exactly.
 */
@Entity
@Table(name = "refresh_tokens")
public class RefreshToken {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "user_id", nullable = false, updatable = false)
	private User user;

	@Column(name = "token_hash", nullable = false, length = 64, updatable = false)
	private String tokenHash;

	@Column(name = "family_id", nullable = false, updatable = false)
	private UUID familyId;

	@Column(name = "expires_at", nullable = false, updatable = false)
	private Instant expiresAt;

	@Column(name = "revoked_at")
	private Instant revokedAt;

	@Enumerated(EnumType.STRING)
	@Column(name = "revoke_reason", length = 20)
	private RevokeReason revokeReason;

	/** Kept as a plain id: the service never needs to load the replacement through this link. */
	@Column(name = "replaced_by_id")
	private Long replacedById;

	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;

	@Column(name = "last_used_at")
	private Instant lastUsedAt;

	/** For JPA only. */
	protected RefreshToken() {
	}

	/**
	 * @param tokenHash the SHA-256 hex hash of the raw token, never the raw token itself
	 */
	public RefreshToken(User user, String tokenHash, UUID familyId, Instant expiresAt, Instant createdAt) {
		this.user = Objects.requireNonNull(user, "user must not be null");
		this.tokenHash = Objects.requireNonNull(tokenHash, "tokenHash must not be null");
		this.familyId = Objects.requireNonNull(familyId, "familyId must not be null");
		this.expiresAt = Objects.requireNonNull(expiresAt, "expiresAt must not be null");
		this.createdAt = Objects.requireNonNull(createdAt, "createdAt must not be null");
	}

	public boolean isRevoked() {
		return revokedAt != null;
	}

	public boolean isExpiredAt(Instant now) {
		return !now.isBefore(expiresAt);
	}

	public void revoke(Instant at, RevokeReason reason) {
		this.revokedAt = Objects.requireNonNull(at, "at must not be null");
		this.revokeReason = Objects.requireNonNull(reason, "reason must not be null");
	}

	/** Marks this token as used and replaced by {@code next}, which must already be saved. */
	public void rotateTo(RefreshToken next, Instant at) {
		revoke(at, RevokeReason.ROTATED);
		this.lastUsedAt = at;
		this.replacedById = Objects.requireNonNull(next.getId(), "the replacement must be saved first");
	}

	public Long getId() {
		return id;
	}

	public User getUser() {
		return user;
	}

	public String getTokenHash() {
		return tokenHash;
	}

	public UUID getFamilyId() {
		return familyId;
	}

	public Instant getExpiresAt() {
		return expiresAt;
	}

	public Instant getRevokedAt() {
		return revokedAt;
	}

	public RevokeReason getRevokeReason() {
		return revokeReason;
	}

	public Long getReplacedById() {
		return replacedById;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}

	public Instant getLastUsedAt() {
		return lastUsedAt;
	}

	/** Same rules as {@code User}: equal when it is the same database row. */
	@Override
	public boolean equals(Object other) {
		if (this == other) {
			return true;
		}
		if (!(other instanceof RefreshToken that)) {
			return false;
		}
		return id != null && id.equals(that.getId());
	}

	@Override
	public int hashCode() {
		return RefreshToken.class.hashCode();
	}

	/** Leaves out the hash: it is not secret, but there is no reason to spread it through logs. */
	@Override
	public String toString() {
		return "RefreshToken[id=" + id + ", familyId=" + familyId + ", expiresAt=" + expiresAt + ", revokeReason="
				+ revokeReason + "]";
	}

}
