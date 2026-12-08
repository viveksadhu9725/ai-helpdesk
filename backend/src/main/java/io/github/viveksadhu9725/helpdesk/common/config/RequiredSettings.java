package io.github.viveksadhu9725.helpdesk.common.config;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.boot.context.event.ApplicationPreparedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.core.env.Environment;

/**
 * Refuses to start when a setting the deployment cannot work without is missing, and names every
 * missing one at once.
 *
 * <p>Without this check the application would start and fail later, somewhere else: an unresolved
 * {@code ${DB_URL}} shows up as a connection attempt to the literal text {@code ${DB_URL}}, and a
 * missing signing key only breaks the first login. In a container that difference matters, because
 * nobody is watching the log: the container must stop with a message that says what to set.
 *
 * <p>It is registered in {@code HelpdeskApplication.main}, so it runs for a real start (the jar,
 * {@code spring-boot:run}, the container) but not in tests, which bring their own settings. It
 * runs on {@link ApplicationPreparedEvent}, after every configuration file and environment
 * variable has been read and before the first bean is created.
 *
 * @see io.github.viveksadhu9725.helpdesk.common.security.JwtProperties for the checks on the
 * contents of the signing key
 */
public final class RequiredSettings implements ApplicationListener<ApplicationPreparedEvent> {

	/**
	 * Settings every start needs, as "Spring property" to "environment variable: what it is for".
	 * A {@link LinkedHashMap} keeps them in the order they are reported.
	 */
	private static final Map<String, String> ALWAYS = new LinkedHashMap<>();

	/** Settings only the deployed application needs. Locally, application.yml has defaults. */
	private static final Map<String, String> PROD = new LinkedHashMap<>();

	static {
		ALWAYS.put("helpdesk.jwt.secret",
				"JWT_SECRET: base64 of at least 32 random bytes; it signs the access tokens");
		PROD.put("spring.datasource.url",
				"DB_URL: the database, for example jdbc:postgresql://db.example.com:5432/helpdesk");
		PROD.put("spring.datasource.username", "DB_USERNAME: the database user");
		PROD.put("spring.datasource.password", "DB_PASSWORD: the password of that user");
	}

	@Override
	public void onApplicationEvent(ApplicationPreparedEvent event) {
		check(event.getApplicationContext().getEnvironment());
	}

	/**
	 * Throws when a required setting has no value, listing all of them.
	 *
	 * @param environment the settings of the application that is starting
	 * @throws IllegalStateException if at least one required setting is missing or blank
	 */
	public static void check(Environment environment) {
		List<String> missing = new ArrayList<>();
		collectMissing(environment, ALWAYS, missing);
		if (environment.matchesProfiles("prod")) {
			collectMissing(environment, PROD, missing);
		}
		if (!missing.isEmpty()) {
			throw new IllegalStateException(message(missing));
		}
	}

	private static void collectMissing(Environment environment, Map<String, String> required, List<String> missing) {
		required.forEach((property, description) -> {
			if (!hasValue(environment, property)) {
				missing.add(description);
			}
		});
	}

	/**
	 * A setting counts as set when it resolves to text that is not blank. A placeholder that cannot
	 * be resolved ({@code ${DB_URL}} with no {@code DB_URL} anywhere) makes
	 * {@code getProperty} throw, which means exactly the same thing here: no value.
	 */
	private static boolean hasValue(Environment environment, String property) {
		try {
			String value = environment.getProperty(property);
			return value != null && !value.isBlank();
		}
		catch (IllegalArgumentException ex) {
			return false;
		}
	}

	/** Reads as a short note to whoever starts the application, not as a stack trace. */
	private static String message(List<String> missing) {
		StringBuilder text = new StringBuilder();
		text.append(missing.size() == 1 ? "A required setting is missing." : missing.size() + " required settings are missing.")
			.append(" The application will not start without it:")
			.append(System.lineSeparator());
		for (String description : missing) {
			text.append(System.lineSeparator()).append("  - ").append(description);
		}
		return text.append(System.lineSeparator())
			.append(System.lineSeparator())
			.append("Set them as environment variables and start again. In a container: the environment of the ")
			.append("service. Locally: the repository's .env file (see .env.example). No value is ever logged.")
			.toString();
	}

}
