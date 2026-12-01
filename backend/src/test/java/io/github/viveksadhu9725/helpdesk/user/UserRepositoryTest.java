package io.github.viveksadhu9725.helpdesk.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import io.github.viveksadhu9725.helpdesk.MutableClock;
import io.github.viveksadhu9725.helpdesk.RepositoryTest;
import jakarta.persistence.EntityManager;

@RepositoryTest
class UserRepositoryTest {

	private static final String HASH = "$2a$12$abcdefghijklmnopqrstuuJ1v4YvQ2pE8l6Gq3nS0mXyZcB7kD5eW";

	@Autowired
	private UserRepository users;

	@Autowired
	private EntityManager entityManager;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private MutableClock clock;

	@BeforeEach
	void resetClock() {
		clock.setInstant(RepositoryTest.START);
	}

	@Test
	void savedUserIsFoundByNormalizedEmail() {
		users.saveAndFlush(new User("  Asha.Rao@Example.COM ", HASH, "Asha Rao", Role.CUSTOMER));
		entityManager.clear();

		var found = users.findByEmail(EmailNormalizer.normalize("ASHA.RAO@example.com"));

		assertThat(found).hasValueSatisfying(user -> {
			assertThat(user.getEmail()).isEqualTo("asha.rao@example.com");
			assertThat(user.getFullName()).isEqualTo("Asha Rao");
			assertThat(user.getRole()).isEqualTo(Role.CUSTOMER);
			assertThat(user.isActive()).isTrue();
			assertThat(user.getLastLoginAt()).isNull();
		});
		assertThat(users.existsByEmail("asha.rao@example.com")).isTrue();
		assertThat(users.existsByEmail("someone.else@example.com")).isFalse();
	}

	@Test
	void secondUserWithSameEmailIsRejectedByDatabase() {
		users.saveAndFlush(new User("asha@example.com", HASH, "Asha", Role.CUSTOMER));

		// Different case and spaces normalize to the same address, so the unique constraint catches it.
		var duplicate = new User(" ASHA@example.com", HASH, "Another Asha", Role.AGENT);

		assertThatThrownBy(() -> users.saveAndFlush(duplicate))
			.isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void unknownRoleIsRejectedByCheckConstraint() {
		assertThatThrownBy(() -> insertRaw("ravi@example.com", "Ravi", "SUPERUSER"))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("users_role_check");
	}

	@Test
	void uppercaseEmailIsRejectedByCheckConstraint() {
		assertThatThrownBy(() -> insertRaw("Ravi@Example.com", "Ravi", "CUSTOMER"))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("users_email_normalized_check");
	}

	@Test
	void emailWithSurroundingSpacesIsRejectedByCheckConstraint() {
		assertThatThrownBy(() -> insertRaw(" ravi@example.com", "Ravi", "CUSTOMER"))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("users_email_normalized_check");
	}

	@Test
	void blankFullNameIsRejectedByCheckConstraint() {
		assertThatThrownBy(() -> insertRaw("ravi@example.com", "   ", "CUSTOMER"))
			.isInstanceOf(DataIntegrityViolationException.class)
			.hasMessageContaining("users_full_name_check");
	}

	@Test
	void validRowInsertedWithSqlGetsDefaultActiveFlag() {
		insertRaw("ravi@example.com", "Ravi", "AGENT");

		assertThat(users.findByEmail("ravi@example.com")).hasValueSatisfying(user -> {
			assertThat(user.getRole()).isEqualTo(Role.AGENT);
			assertThat(user.isActive()).isTrue();
		});
	}

	@Test
	void timestampsComeFromTheInjectedClock() {
		var user = users.saveAndFlush(new User("meera@example.com", HASH, "Meera", Role.AGENT));

		assertThat(user.getCreatedAt()).isEqualTo(RepositoryTest.START);
		assertThat(user.getUpdatedAt()).isEqualTo(RepositoryTest.START);

		clock.advance(Duration.ofHours(2));
		user.changeFullName("Meera Iyer");
		users.saveAndFlush(user);
		entityManager.clear();

		var reloaded = users.findById(user.getId()).orElseThrow();
		assertThat(reloaded.getCreatedAt()).isEqualTo(RepositoryTest.START);
		assertThat(reloaded.getUpdatedAt()).isEqualTo(RepositoryTest.START.plus(Duration.ofHours(2)));
	}

	@Test
	void countByRoleAndActiveTrueCountsOnlyActiveUsersWithThatRole() {
		users.save(new User("admin1@example.com", HASH, "Admin One", Role.ADMIN));
		var retired = new User("admin2@example.com", HASH, "Admin Two", Role.ADMIN);
		retired.deactivate();
		users.save(retired);
		users.save(new User("agent@example.com", HASH, "Agent", Role.AGENT));
		users.flush();

		assertThat(users.countByRoleAndActiveTrue(Role.ADMIN)).isEqualTo(1);
		assertThat(users.countByRoleAndActiveTrue(Role.CUSTOMER)).isZero();
	}

	private void insertRaw(String email, String fullName, String role) {
		Instant now = clock.instant();
		jdbc.update("""
				INSERT INTO users (email, password_hash, full_name, role, created_at, updated_at)
				VALUES (?, ?, ?, ?, ?, ?)
				""", email, HASH, fullName, role, java.sql.Timestamp.from(now), java.sql.Timestamp.from(now));
	}

}
