package io.github.viveksadhu9725.helpdesk.common.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Properties;

import org.junit.jupiter.api.Test;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.diagnostics.FailureAnalyzer;

class MissingSettingsFailureAnalyzerTest {

	private final MissingSettingsFailureAnalyzer analyzer = new MissingSettingsFailureAnalyzer();

	@Test
	void describesWhatIsMissingAndWhatToDoAboutIt() {
		var cause = new MissingSettingsException(List.of("JWT_SECRET: it signs the access tokens"));

		FailureAnalysis analysis = this.analyzer.analyze(cause);

		assertThat(analysis.getDescription()).contains("A required setting is missing")
			.contains("JWT_SECRET: it signs the access tokens");
		assertThat(analysis.getAction()).contains("environment variables").contains(".env");
		assertThat(analysis.getCause()).isSameAs(cause);
	}

	@Test
	void countsTheMissingSettings() {
		var cause = new MissingSettingsException(List.of("DB_URL: the database", "DB_PASSWORD: the password"));

		assertThat(this.analyzer.analyze(cause).getDescription()).contains("2 required settings are missing");
	}

	@Test
	void leavesOtherFailuresToTheirOwnAnalyzers() {
		assertThat(this.analyzer.analyze(new IllegalStateException("something else"))).isNull();
	}

	/**
	 * Without the entry in META-INF/spring.factories, Spring Boot never asks this analyzer, and the
	 * failure would come out as a stack trace again. Reading the file is the only way to see that
	 * the registration is still there: nothing else refers to the class by name.
	 */
	@Test
	void isRegisteredSoThatSpringBootFindsIt() throws IOException {
		List<String> registrations = new ArrayList<>();
		Enumeration<URL> files = getClass().getClassLoader().getResources("META-INF/spring.factories");
		while (files.hasMoreElements()) {
			Properties properties = new Properties();
			try (InputStream in = files.nextElement().openStream()) {
				properties.load(in);
			}
			registrations.add(properties.getProperty(FailureAnalyzer.class.getName(), ""));
		}

		assertThat(registrations).anyMatch(names -> names.contains(MissingSettingsFailureAnalyzer.class.getName()));
	}

}
