package io.github.viveksadhu9725.helpdesk.common.config;

import java.util.ArrayList;
import java.util.Collections;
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
 * <p>What counts as "required" depends on the profile the other way round from what one might
 * expect: the database settings are required for every start that is <em>not</em> development or
 * test. A check for {@code prod} would be skipped by a start with a misspelled profile name,
 * which is the start most in need of it.
 *
 * <p>It is registered in {@code HelpdeskApplication.main}, so it runs for a real start (the jar,
 * {@code spring-boot:run}, the container) but not in tests, which bring their own settings. It
 * runs on {@link ApplicationPreparedEvent}, after every configuration file and environment
 * variable has been read and before the first bean is created.
 *
 * @see io.github.viveksadhu9725.helpdesk.common.security.JwtProperties for the checks on the
 * contents of the signing key
 * @see MissingSettingsFailureAnalyzer for what the failure looks like in the log
 */
public final class RequiredSettings implements ApplicationListener<ApplicationPreparedEvent> {

	/**
	 * Settings every start needs, as "Spring property" to "environment variable: what it is for".
	 * The order is the order they are reported in.
	 */
	private static final Map<String, String> ALWAYS = ordered(Map.entry("helpdesk.jwt.secret",
			"JWT_SECRET: base64 of at least 32 random bytes; it signs the access tokens"));

	/**
	 * Settings the connection to the AI service needs, required only when {@code AI_ENABLED} is
	 * true. Switched off, the backend runs with neither of them set and never calls the service.
	 *
	 * <p>{@code AiProperties} refuses the same combination when it is bound, which is what makes the
	 * requirement true in every context rather than only in a real start. The reason it is listed
	 * here as well is the message: this check runs before the first bean exists, so a container
	 * started without the token stops with one short note naming it alongside anything else that is
	 * missing, instead of a binding failure in the middle of a stack trace.
	 */
	private static final Map<String, String> AI = ordered(
			Map.entry("helpdesk.ai.service-url",
					"AI_SERVICE_URL: the base address of the AI service, for example http://localhost:8000"),
			Map.entry("helpdesk.ai.internal-token",
					"AI_INTERNAL_TOKEN: the secret shared with the AI service; it must match INTERNAL_TOKEN there"));

	/**
	 * Settings a deployment needs. The dev and test profiles bring their own values for these; any
	 * other start, including one with a misspelled profile name or none at all, has to provide
	 * them, because application.yml deliberately has no default for a database.
	 */
	private static final Map<String, String> DEPLOYMENT = ordered(
			Map.entry("spring.datasource.url",
					"DB_URL: the database, for example jdbc:postgresql://db.example.com:5432/helpdesk"),
			Map.entry("spring.datasource.username", "DB_USERNAME: the database user"),
			Map.entry("spring.datasource.password", "DB_PASSWORD: the password of that user"));

	@Override
	public void onApplicationEvent(ApplicationPreparedEvent event) {
		check(event.getApplicationContext().getEnvironment());
	}

	/**
	 * Throws when a required setting has no value, listing all of them.
	 *
	 * @param environment the settings of the application that is starting
	 * @throws MissingSettingsException if at least one required setting is missing or blank
	 */
	public static void check(Environment environment) {
		List<String> missing = new ArrayList<>();
		collectMissing(environment, ALWAYS, missing);
		// Anything that is not a development or test start is treated as a deployment. Asking for
		// "prod" instead would let SPRING_PROFILES_ACTIVE=production, or an empty value, skip the
		// check, which is exactly the mistake worth catching.
		if (!environment.matchesProfiles("dev | test")) {
			collectMissing(environment, DEPLOYMENT, missing);
		}
		// Only when the AI is switched on. A start with AI_ENABLED unset, or set to anything that is
		// not "true", is a start that never calls the AI service and needs neither setting.
		if (isOn(environment, "helpdesk.ai.enabled")) {
			collectMissing(environment, AI, missing);
		}
		if (!missing.isEmpty()) {
			throw new MissingSettingsException(missing);
		}
	}

	/**
	 * Whether a switch is on, using Spring's own idea of a boolean so that {@code true}, {@code on},
	 * {@code yes} and {@code 1} all mean the same here as they do when the setting is bound.
	 *
	 * <p>A value that is not a boolean at all counts as off, deliberately. Saying what a bad
	 * {@code AI_ENABLED=maybe} means is not this check's job - the binding of the properties reports
	 * it, naming the property and the value - and letting the conversion failure out of here instead
	 * would replace that message with a stack trace, from a point in the start where there is not yet
	 * anything to turn it into a short note.
	 */
	private static boolean isOn(Environment environment, String property) {
		try {
			return environment.getProperty(property, Boolean.class, false);
		}
		catch (RuntimeException ex) {
			return false;
		}
	}

	private static void collectMissing(Environment environment, Map<String, String> required, List<String> missing) {
		required.forEach((property, description) -> {
			if (!hasValue(environment, property)) {
				missing.add(description);
			}
		});
	}

	/** {@code Map.of} does not keep the order of its entries, and the order is the report's order. */
	@SafeVarargs
	private static Map<String, String> ordered(Map.Entry<String, String>... entries) {
		Map<String, String> map = new LinkedHashMap<>();
		for (Map.Entry<String, String> entry : entries) {
			map.put(entry.getKey(), entry.getValue());
		}
		return Collections.unmodifiableMap(map);
	}

	/**
	 * A setting counts as set when it resolves to text that is not blank. A placeholder that cannot
	 * be resolved ({@code ${DB_URL}} with no {@code DB_URL} anywhere) makes {@code getProperty}
	 * throw, which means exactly the same thing here: no value.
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

}
