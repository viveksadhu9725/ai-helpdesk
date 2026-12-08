package io.github.viveksadhu9725.helpdesk.demo;

import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

import org.springframework.boot.context.properties.ConfigurationProperties;

import io.github.viveksadhu9725.helpdesk.user.PasswordPolicy;

/**
 * The passwords of the demo accounts, one for each role, from {@code DEMO_ADMIN_PASSWORD},
 * {@code DEMO_AGENT_PASSWORD} and {@code DEMO_CUSTOMER_PASSWORD}. Only the dev profile has defaults for them.
 *
 * <p>Those of the agents and customers are meant to be published. So none of the three may be used twice, or
 * be the password of the real admin: whoever reads a published one must not get in as an admin with it.
 */
@ConfigurationProperties(prefix = "helpdesk.demo")
record DemoProperties(String adminPassword, String agentPassword, String customerPassword) {

	/**
	 * @param realAdminPassword {@code ADMIN_PASSWORD}; null or empty if there is none
	 * @throws IllegalStateException that says what is wrong, without any password
	 */
	void check(PasswordPolicy policy, String realAdminPassword) {
		check(policy, "DEMO_ADMIN_PASSWORD", adminPassword);
		check(policy, "DEMO_AGENT_PASSWORD", agentPassword);
		check(policy, "DEMO_CUSTOMER_PASSWORD", customerPassword);
		List<String> all = Stream.of(adminPassword, agentPassword, customerPassword, realAdminPassword)
			.filter(Objects::nonNull)
			.toList();
		if (all.stream().distinct().count() < all.size()) {
			throw new IllegalStateException("DEMO_ADMIN_PASSWORD, DEMO_AGENT_PASSWORD, DEMO_CUSTOMER_PASSWORD and "
					+ "ADMIN_PASSWORD must all be different. Change them in the environment or in .env and restart.");
		}
	}

	private static void check(PasswordPolicy policy, String variable, String password) {
		List<String> violations = policy.violations(password);
		if (!violations.isEmpty()) {
			throw new IllegalStateException(variable + " is not accepted: " + String.join(" ", violations)
					+ " The demo profile needs it. Set it in the environment or in .env and restart.");
		}
	}

	/** Records print every field by default; this one must never show a password. */
	@Override
	public String toString() {
		return "DemoProperties[******]";
	}

}
