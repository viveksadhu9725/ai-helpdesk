package io.github.viveksadhu9725.helpdesk.common.config;

import java.time.Clock;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Provides the application clock. Code asks for a {@link Clock} instead of calling
 * {@code Instant.now()}, so tests can replace it with a fixed clock (for example to test SLA deadlines).
 */
@Configuration(proxyBeanMethods = false)
public class TimeConfig {

	@Bean
	public Clock clock() {
		return Clock.systemUTC();
	}

}
