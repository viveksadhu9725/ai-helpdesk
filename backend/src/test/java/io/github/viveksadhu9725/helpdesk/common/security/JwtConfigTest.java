package io.github.viveksadhu9725.helpdesk.common.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.security.oauth2.jwt.JwtDecoder;

import io.github.viveksadhu9725.helpdesk.common.config.TimeConfig;

/** Startup behaviour: the application must not start without a usable signing secret. */
class JwtConfigTest {

	private final ApplicationContextRunner runner = new ApplicationContextRunner()
		.withUserConfiguration(TimeConfig.class, JwtConfig.class, PropertiesConfiguration.class)
		.withPropertyValues("helpdesk.jwt.access-ttl=15m");

	@Test
	void startsWithAValidSecret() {
		runner.withPropertyValues("helpdesk.jwt.secret=" + JwtPropertiesTest.TEST_SECRET)
			.run(context -> assertThat(context).hasNotFailed().hasSingleBean(JwtDecoder.class));
	}

	@Test
	void failsToStartWithoutASecret() {
		runner.withPropertyValues("helpdesk.jwt.secret=")
			.run(context -> assertThat(context).hasFailed()
				.getFailure()
				.rootCause()
				.hasMessageContaining("JWT_SECRET is not set"));
	}

	@Test
	void failsToStartWithASecretShorterThan256Bits() {
		runner.withPropertyValues("helpdesk.jwt.secret=" + JwtPropertiesTest.base64("too-short"))
			.run(context -> assertThat(context).hasFailed()
				.getFailure()
				.rootCause()
				.hasMessageContaining("at least 32 bytes"));
	}

	@EnableConfigurationProperties(JwtProperties.class)
	static class PropertiesConfiguration {

	}

}
