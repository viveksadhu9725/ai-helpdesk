package io.github.viveksadhu9725.helpdesk.notification;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.PropertySourcesPlaceholdersResolver;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.context.ApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mail.javamail.JavaMailSenderImpl;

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
		assertThat(settings.host()).isEmpty();
		assertThat(settings.from()).isEmpty();
		assertThat(settings.baseUrl()).isEmpty();
	}

	@Test
	void theVariablesSwitchEmailsOn() throws IOException {
		NotificationMailProperties settings = bind(
				Map.of("MAIL_ENABLED", "true", "MAIL_HOST", "smtp.example.com", "MAIL_FROM", "help@example.com",
						"APP_BASE_URL", "https://help.example.com"),
				"application-prod.yml", "application.yml");

		assertThat(settings.enabled()).isTrue();
		assertThat(settings.host()).isEqualTo("smtp.example.com");
		assertThat(settings.from()).isEqualTo("help@example.com");
		assertThat(settings.baseUrl()).isEqualTo("https://help.example.com");
	}

	/** There is one thread for emails, and the default is to wait forever. */
	@Test
	void aMailServerThatDoesNotAnswerIsGivenUp(@Autowired JavaMailSenderImpl sender) {
		assertThat(sender.getJavaMailProperties()).containsEntry("mail.smtp.connectiontimeout", "5000")
			.containsEntry("mail.smtp.timeout", "30000")
			.containsEntry("mail.smtp.writetimeout", "5000");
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
		return bind(Map.of(), files);
	}

	private static NotificationMailProperties bind(Map<String, Object> variables, String... files)
			throws IOException {
		MutablePropertySources sources = new MutablePropertySources();
		sources.addFirst(new MapPropertySource("variables", variables));
		YamlPropertySourceLoader loader = new YamlPropertySourceLoader();
		for (String file : files) {
			loader.load(file, new ClassPathResource(file)).forEach(sources::addLast);
		}
		Binder binder = new Binder(ConfigurationPropertySources.from(sources),
				new PropertySourcesPlaceholdersResolver(sources));
		return binder.bind("helpdesk.mail", NotificationMailProperties.class).get();
	}

}
