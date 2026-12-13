package io.github.viveksadhu9725.helpdesk;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.ClassPathResource;

/**
 * Which port the server listens on. Hosting platforms hand the port to the application in the
 * {@code PORT} variable and then look for an open port there; a service that listens somewhere else
 * is reported as not answering and the deployment fails.
 *
 * <p>{@code SERVER_PORT} is the environment-variable spelling of {@code server.port} itself, so
 * Spring reads it without any help from the configuration file. It keeps working and, being a real
 * environment variable, it wins over the file's {@code ${PORT:8080}}. That order is on purpose:
 * {@code PORT} is the platform's choice, {@code SERVER_PORT} is mine.
 */
class ServerPortTest {

	@Test
	void withoutAnyVariableItIsTheLocalDefault() throws IOException {
		assertThat(port(Map.of())).isEqualTo("8080");
	}

	/** What a Render web service does: it sets PORT (10000 unless changed) and scans for it. */
	@Test
	void theHostingPlatformsPortIsUsed() throws IOException {
		assertThat(port(Map.of("PORT", "10000"))).isEqualTo("10000");
	}

	@Test
	void serverPortStillWorks() throws IOException {
		assertThat(port(Map.of("SERVER_PORT", "9090"))).isEqualTo("9090");
	}

	@Test
	void serverPortWinsOverThePlatformsPort() throws IOException {
		assertThat(port(Map.of("PORT", "10000", "SERVER_PORT", "9090"))).isEqualTo("9090");
	}

	/**
	 * Resolves {@code server.port} the way a real start does: the given variables as the process
	 * environment (which is where relaxed binding of {@code SERVER_PORT} comes from), with
	 * application.yml behind them.
	 */
	private static String port(Map<String, Object> variables) throws IOException {
		StandardEnvironment environment = new StandardEnvironment();
		// The real environment is replaced by the given one, and the JVM's system properties are
		// taken out: a -Dserver.port on the test run would otherwise decide the answer.
		environment.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
		environment.getPropertySources()
			.replace(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, new SystemEnvironmentPropertySource(
					StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, variables));
		new YamlPropertySourceLoader().load("application.yml", new ClassPathResource("application.yml"))
			.forEach(environment.getPropertySources()::addLast);
		return environment.getProperty("server.port");
	}

}
