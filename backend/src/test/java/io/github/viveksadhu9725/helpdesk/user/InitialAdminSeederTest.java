package io.github.viveksadhu9725.helpdesk.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import io.github.viveksadhu9725.helpdesk.RepositoryTest;
import io.github.viveksadhu9725.helpdesk.common.security.PasswordConfig;
import io.github.viveksadhu9725.helpdesk.user.InitialAdminSeeder.Outcome;

@RepositoryTest
@ExtendWith(OutputCaptureExtension.class)
class InitialAdminSeederTest {

	private static final String ADMIN_PASSWORD = "Seed-Admin-2026";

	private static final String OTHER_HASH = "$2a$12$abcdefghijklmnopqrstuuJ1v4YvQ2pE8l6Gq3nS0mXyZcB7kD5eW";

	private final PasswordEncoder encoder = new PasswordConfig().passwordEncoder();

	@Autowired
	private UserRepository users;

	@Test
	void createsTheAdminWhenNoneExists(CapturedOutput output) {
		var outcome = seeder(" Admin@Example.COM ", ADMIN_PASSWORD).seed();

		assertThat(outcome).isEqualTo(Outcome.CREATED);
		var admin = users.findByEmail("admin@example.com").orElseThrow();
		assertThat(admin.getRole()).isEqualTo(Role.ADMIN);
		assertThat(admin.isActive()).isTrue();
		assertThat(admin.getFullName()).isEqualTo("Administrator");
		assertThat(admin.getPasswordHash()).startsWith("$2").isNotEqualTo(ADMIN_PASSWORD);
		assertThat(encoder.matches(ADMIN_PASSWORD, admin.getPasswordHash())).isTrue();
		assertThat(output).contains("Created initial admin admin@example.com").doesNotContain(ADMIN_PASSWORD);
	}

	@Test
	void secondRunCreatesNothing() {
		var seeder = seeder("admin@example.com", ADMIN_PASSWORD);
		seeder.seed();

		var secondOutcome = seeder.seed();

		assertThat(secondOutcome).isEqualTo(Outcome.ADMIN_EXISTS);
		assertThat(users.count()).isEqualTo(1);
	}

	@ParameterizedTest
	@CsvSource(nullValues = "null", value = {
			"null,              null",
			"'',                ''",
			"admin@example.com, null",
			"null,              Seed-Admin-2026",
			"'   ',             Seed-Admin-2026",
	})
	void skipsWithAWarningWhenValuesAreMissing(String email, String password, CapturedOutput output) {
		var outcome = seeder(email, password).seed();

		assertThat(outcome).isEqualTo(Outcome.NOT_CONFIGURED);
		assertThat(users.count()).isZero();
		assertThat(output).contains("WARN").contains("ADMIN_EMAIL and ADMIN_PASSWORD");
	}

	@Test
	void leavesAnExistingAdminUntouched() {
		users.saveAndFlush(new User("boss@example.com", OTHER_HASH, "The Boss", Role.ADMIN));

		var outcome = seeder("admin@example.com", ADMIN_PASSWORD).seed();

		assertThat(outcome).isEqualTo(Outcome.ADMIN_EXISTS);
		assertThat(users.findAll()).singleElement().satisfies(admin -> {
			assertThat(admin.getEmail()).isEqualTo("boss@example.com");
			assertThat(admin.getPasswordHash()).isEqualTo(OTHER_HASH);
		});
	}

	@Test
	void anInactiveAdminDoesNotCountAsAnAdmin() {
		var retired = new User("retired@example.com", OTHER_HASH, "Retired", Role.ADMIN);
		retired.deactivate();
		users.saveAndFlush(retired);

		var outcome = seeder("admin@example.com", ADMIN_PASSWORD).seed();

		assertThat(outcome).isEqualTo(Outcome.CREATED);
		assertThat(users.countByRoleAndActiveTrue(Role.ADMIN)).isEqualTo(1);
	}

	@Test
	void weakPasswordFailsWithAClearMessage() {
		var seeder = seeder("admin@example.com", "onlyweakletters");

		assertThatIllegalStateException().isThrownBy(seeder::seed)
			.withMessageContaining("ADMIN_PASSWORD")
			.withMessageContaining("Password must contain at least one digit.")
			.withMessageNotContaining("onlyweakletters");
		assertThat(users.count()).isZero();
	}

	@Test
	void doesNotPromoteAnExistingAccountWithTheAdminEmail(CapturedOutput output) {
		users.saveAndFlush(new User("admin@example.com", OTHER_HASH, "Someone", Role.CUSTOMER));

		var outcome = seeder("admin@example.com", ADMIN_PASSWORD).seed();

		assertThat(outcome).isEqualTo(Outcome.EMAIL_TAKEN);
		var account = users.findByEmail("admin@example.com").orElseThrow();
		assertThat(account.getRole()).isEqualTo(Role.CUSTOMER);
		assertThat(account.getPasswordHash()).isEqualTo(OTHER_HASH);
		assertThat(output).contains("WARN").contains("already belongs to an account");
	}

	@Test
	void doesNotReactivateADeactivatedAdminWithTheAdminEmail() {
		var retired = new User("admin@example.com", OTHER_HASH, "Retired Admin", Role.ADMIN);
		retired.deactivate();
		users.saveAndFlush(retired);

		var outcome = seeder("admin@example.com", ADMIN_PASSWORD).seed();

		assertThat(outcome).isEqualTo(Outcome.EMAIL_TAKEN);
		var account = users.findByEmail("admin@example.com").orElseThrow();
		assertThat(account.isActive()).isFalse();
		assertThat(account.getPasswordHash()).isEqualTo(OTHER_HASH);
	}

	private InitialAdminSeeder seeder(String email, String password) {
		return new InitialAdminSeeder(users, encoder, new PasswordPolicy(), new AdminProperties(email, password));
	}

}
