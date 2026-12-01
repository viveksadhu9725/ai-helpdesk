package io.github.viveksadhu9725.helpdesk.user;

import java.time.Instant;
import java.util.Objects;

import io.github.viveksadhu9725.helpdesk.common.persistence.AuditedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * A person who can sign in. The email is always stored normalized (see {@link EmailNormalizer});
 * the password is only ever stored as a hash.
 */
@Entity
@Table(name = "users")
public class User extends AuditedEntity {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(nullable = false, length = 254)
	private String email;

	@Column(name = "password_hash", nullable = false, length = 100)
	private String passwordHash;

	@Column(name = "full_name", nullable = false, length = 100)
	private String fullName;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 20)
	private Role role;

	@Column(nullable = false)
	private boolean active = true;

	@Column(name = "last_login_at")
	private Instant lastLoginAt;

	/** For JPA only. */
	protected User() {
	}

	/**
	 * Creates an active user. The email is normalized here as well, so an entity can never hold
	 * an address the database would reject.
	 *
	 * @param passwordHash an already hashed password, never the raw one
	 */
	public User(String email, String passwordHash, String fullName, Role role) {
		this.email = EmailNormalizer.normalize(email);
		this.passwordHash = Objects.requireNonNull(passwordHash, "passwordHash must not be null");
		this.fullName = Objects.requireNonNull(fullName, "fullName must not be null");
		this.role = Objects.requireNonNull(role, "role must not be null");
	}

	public void changeFullName(String fullName) {
		this.fullName = Objects.requireNonNull(fullName, "fullName must not be null");
	}

	public void changeRole(Role role) {
		this.role = Objects.requireNonNull(role, "role must not be null");
	}

	/** @param passwordHash an already hashed password, never the raw one */
	public void changePasswordHash(String passwordHash) {
		this.passwordHash = Objects.requireNonNull(passwordHash, "passwordHash must not be null");
	}

	public void activate() {
		this.active = true;
	}

	public void deactivate() {
		this.active = false;
	}

	public void recordLogin(Instant at) {
		this.lastLoginAt = Objects.requireNonNull(at, "at must not be null");
	}

	public Long getId() {
		return id;
	}

	public String getEmail() {
		return email;
	}

	public String getPasswordHash() {
		return passwordHash;
	}

	public String getFullName() {
		return fullName;
	}

	public Role getRole() {
		return role;
	}

	public boolean isActive() {
		return active;
	}

	public Instant getLastLoginAt() {
		return lastLoginAt;
	}

	/**
	 * Two users are equal when they are the same database row. A user that is not saved yet has
	 * no id and is only equal to itself. Uses {@code instanceof} and the getter so that Hibernate
	 * proxies (subclasses of this class) compare correctly.
	 */
	@Override
	public boolean equals(Object other) {
		if (this == other) {
			return true;
		}
		if (!(other instanceof User that)) {
			return false;
		}
		return id != null && id.equals(that.getId());
	}

	/**
	 * Constant on purpose: the id is assigned on insert, and a hash code that changed at that
	 * moment would lose the entity inside a {@code HashSet}.
	 */
	@Override
	public int hashCode() {
		return User.class.hashCode();
	}

	/** Never includes the password hash, so a user can be logged safely. */
	@Override
	public String toString() {
		return "User[id=" + id + ", email=" + email + ", role=" + role + ", active=" + active + "]";
	}

}
