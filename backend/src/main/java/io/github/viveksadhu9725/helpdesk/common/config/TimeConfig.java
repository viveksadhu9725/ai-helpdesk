package io.github.viveksadhu9725.helpdesk.common.config;

import java.time.Clock;
import java.time.Duration;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Provides the application clock. Code asks for a {@link Clock} instead of calling
 * {@code Instant.now()}, so tests can replace it with a fixed clock (for example to test SLA deadlines).
 */
@Configuration(proxyBeanMethods = false)
public class TimeConfig {

	/**
	 * UTC, cut to whole microseconds. PostgreSQL stores {@code timestamptz} with microsecond
	 * precision and rounds anything finer, so without the cut a response could show
	 * {@code ...467879900Z} for a value stored as {@code ...467880Z}.
	 */
	@Bean
	public Clock clock() {
		return Clock.tick(Clock.systemUTC(), Duration.ofNanos(1_000));
	}

}
