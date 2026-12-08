package io.github.viveksadhu9725.helpdesk.demo;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import io.github.viveksadhu9725.helpdesk.IntegrationTest;

/** Demo data gets into a database only when somebody asked for it. */
@IntegrationTest
class DemoProfileTest {

	@Autowired
	private ApplicationContext application;

	@Test
	void theOtherTestsRunWithoutTheSeeder() {
		assertThat(application.getBeansOfType(DemoDataSeeder.class)).isEmpty();
	}

	@ParameterizedTest
	@CsvSource({ "'', false", "dev, false", "prod, false", "test, false", "demo, true", "'dev,demo', true",
			"'prod,demo', true" })
	void theSeederExistsOnlyInTheDemoProfile(String profiles, boolean exists) {
		try (var context = new AnnotationConfigApplicationContext()) {
			context.getEnvironment().setActiveProfiles(profiles.isEmpty() ? new String[0] : profiles.split(","));
			context.register(DemoDataSeeder.class);

			assertThat(context.containsBeanDefinition("demoDataSeeder")).isEqualTo(exists);
		}
	}

}
