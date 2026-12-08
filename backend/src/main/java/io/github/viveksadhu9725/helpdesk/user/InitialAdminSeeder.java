package io.github.viveksadhu9725.helpdesk.user;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Creates the first admin on startup, so a fresh installation can be signed in to without
 * touching the database by hand. Nobody can register as an admin, so without this there would be
 * no way in.
 */
@Component
@Order(InitialAdminSeeder.ORDER)
public class InitialAdminSeeder implements ApplicationRunner {

	/** Before anything else that creates users on startup. */
	public static final int ORDER = 0;

	static final String ADMIN_FULL_NAME = "Administrator";

	private static final Logger log = LoggerFactory.getLogger(InitialAdminSeeder.class);

	/** What a seeding run did. Returned so tests can check the decision, not only its effects. */
	enum Outcome {
		CREATED, ADMIN_EXISTS, NOT_CONFIGURED, EMAIL_TAKEN
	}

	private final UserRepository users;

	private final PasswordEncoder passwordEncoder;

	private final PasswordPolicy passwordPolicy;

	private final AdminProperties properties;

	public InitialAdminSeeder(UserRepository users, PasswordEncoder passwordEncoder, PasswordPolicy passwordPolicy,
			AdminProperties properties) {
		this.users = users;
		this.passwordEncoder = passwordEncoder;
		this.passwordPolicy = passwordPolicy;
		this.properties = properties;
	}

	@Override
	@Transactional
	public void run(ApplicationArguments args) {
		seed();
	}

	/**
	 * Creates the admin from the configured email and password, unless there is nothing to do.
	 * The rules, in order:
	 * <ol>
	 * <li>an active admin already exists: do nothing (the values are only for the very first start);</li>
	 * <li>email or password missing: log a warning and carry on, so the app still starts;</li>
	 * <li>password breaks the {@link PasswordPolicy}: throw, which stops startup. A weak admin
	 * password must never be accepted quietly;</li>
	 * <li>the email belongs to an existing (non-admin or inactive) account: log a warning and leave
	 * that account alone. Turning someone's account into an admin automatically would be a
	 * privilege escalation;</li>
	 * <li>otherwise: create an active ADMIN with the normalized email and the BCrypt hash.</li>
	 * </ol>
	 * The raw password is never logged or stored.
	 *
	 * @throws IllegalStateException if the configured password is too weak
	 */
	@Transactional
	public Outcome seed() {
		if (users.countByRoleAndActiveTrue(Role.ADMIN) > 0) {
			log.debug("An active admin exists, so no initial admin is created");
			return Outcome.ADMIN_EXISTS;
		}
		if (!properties.isConfigured()) {
			log.warn("No active admin exists and no admin was created because ADMIN_EMAIL and ADMIN_PASSWORD "
					+ "are not both set. Set them in the environment or in .env and restart to create the first admin.");
			return Outcome.NOT_CONFIGURED;
		}
		List<String> violations = passwordPolicy.violations(properties.password());
		if (!violations.isEmpty()) {
			throw new IllegalStateException("ADMIN_PASSWORD is not accepted: " + String.join(" ", violations)
					+ " Change it in the environment or in .env and restart.");
		}
		String email = EmailNormalizer.normalize(properties.email());
		if (users.existsByEmail(email)) {
			log.warn("No active admin exists, but ADMIN_EMAIL {} already belongs to an account that is not an "
					+ "active admin. That account is left unchanged; set a different ADMIN_EMAIL to create the first admin.",
					email);
			return Outcome.EMAIL_TAKEN;
		}
		users.save(new User(email, passwordEncoder.encode(properties.password()), ADMIN_FULL_NAME, Role.ADMIN));
		log.info("Created initial admin {}", email);
		return Outcome.CREATED;
	}

}
