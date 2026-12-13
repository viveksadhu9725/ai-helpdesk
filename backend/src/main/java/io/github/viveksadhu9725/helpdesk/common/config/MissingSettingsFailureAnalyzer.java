package io.github.viveksadhu9725.helpdesk.common.config;

import org.springframework.boot.diagnostics.AbstractFailureAnalyzer;
import org.springframework.boot.diagnostics.FailureAnalysis;

/**
 * Turns a {@link MissingSettingsException} into the short "APPLICATION FAILED TO START" note
 * Spring Boot prints, with a description of what is missing and an action to take. The stack trace
 * then only appears with debug logging on, because it says nothing useful about a setting that was
 * never set.
 *
 * <p>Registered in {@code META-INF/spring.factories}, which is how Spring Boot finds failure
 * analyzers: they have to work before the application context exists, so they cannot be beans.
 */
public class MissingSettingsFailureAnalyzer extends AbstractFailureAnalyzer<MissingSettingsException> {

	static final String ACTION = """
			Set the settings above as environment variables and start again.
			  - in a container or on a hosting platform: the environment of the service;
			  - on your own machine: the repository's .env file (see .env.example).
			No value of a setting is ever written to the log.""";

	@Override
	protected FailureAnalysis analyze(Throwable rootFailure, MissingSettingsException cause) {
		return new FailureAnalysis(cause.getMessage(), ACTION, cause);
	}

}
