package io.github.viveksadhu9725.helpdesk.notification;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.PropertySourcesPlaceholdersResolver;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.context.ApplicationContext;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.io.ClassPathResource;

import io.github.viveksadhu9725.helpdesk.IntegrationTest;

/** The email settings of each profile. */
@IntegrationTest
class MailSettingsTest {

	@Test
	void testsNeverSendEmails(@Autowired NotificationMailProperties settings) {
		assertThat(settings.enabled()).isFalse();
	}

	@Test
	void theDevProfileSendsToMailpit() throws IOException {
		NotificationMailProperties settings = bind("application-dev.yml", "application.yml");

		assertThat(settings.enabled()).isTrue();
		assertThat(settings.from()).isEqualTo("helpdesk@localhost");
		assertThat(settings.baseUrl()).isEqualTo("http://localhost:5173");
	}

	/** Without defaults for the rest: a link to localhost would be useless for a real customer. */
	@Test
	void productionSendsNothingUntilItIsSwitchedOn() throws IOException {
		NotificationMailProperties settings = bind("application-prod.yml", "application.yml");

		assertThat(settings.enabled()).isFalse();
		assertThat(settings.from()).isEmpty();
		assertThat(settings.baseUrl()).isEmpty();
	}

	/**
	 * Spring Boot would report the application as down while the mail server is, and the hosting
	 * platform would then restart it for nothing.
	 */
	@Test
	void theMailServerIsNotPartOfTheHealthCheck(@Autowired ApplicationContext context) {
		assertThat(context.containsBean("mailSender")).isTrue();
		assertThat(context.containsBean("mailHealthContributor")).isFalse();
	}

	/** Reads the settings from the given files only (first file wins), without the shell's variables. */
	private static NotificationMailProperties bind(String... files) throws IOException {
		MutablePropertySources sources = new MutablePropertySources();
		YamlPropertySourceLoader loader = new YamlPropertySourceLoader();
		for (String file : files) {
			loader.load(file, new ClassPathResource(file)).forEach(sources::addLast);
		}
		Binder binder = new Binder(ConfigurationPropertySources.from(sources),
				new PropertySourcesPlaceholdersResolver(sources));
		return binder.bind("helpdesk.mail", NotificationMailProperties.class).get();
	}

}
