package io.github.viveksadhu9725.helpdesk.user;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

class AdminPropertiesTest {

	private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
		.withUserConfiguration(PropertiesConfiguration.class);

	@Test
	void bindsEmailAndPassword() {
		contextRunner
			.withPropertyValues("helpdesk.admin.email=admin@example.com", "helpdesk.admin.password=Seed-Admin-2026")
			.run(context -> {
				var properties = context.getBean(AdminProperties.class);
				assertThat(properties.email()).isEqualTo("admin@example.com");
				assertThat(properties.password()).isEqualTo("Seed-Admin-2026");
				assertThat(properties.isConfigured()).isTrue();
			});
	}

	@Test
	void malformedEmailStopsStartup() {
		contextRunner.withPropertyValues("helpdesk.admin.email=not-an-email")
			.run(context -> assertThat(context).hasFailed()
				.getFailure()
				.hasStackTraceContaining("helpdesk.admin.email"));
	}

	@Test
	void missingValuesAreAllowed() {
		contextRunner.run(context -> {
			assertThat(context).hasNotFailed();
			assertThat(context.getBean(AdminProperties.class).isConfigured()).isFalse();
		});
	}

	@Test
	void toStringHidesThePassword() {
		var properties = new AdminProperties("admin@example.com", "Seed-Admin-2026");

		assertThat(properties.toString()).contains("admin@example.com").doesNotContain("Seed-Admin-2026");
	}

	@Configuration(proxyBeanMethods = false)
	@EnableConfigurationProperties(AdminProperties.class)
	static class PropertiesConfiguration {

	}

}
