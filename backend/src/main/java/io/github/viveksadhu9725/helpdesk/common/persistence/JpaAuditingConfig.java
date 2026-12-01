package io.github.viveksadhu9725.helpdesk.common.persistence;

import java.time.Clock;
import java.util.Optional;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.auditing.DateTimeProvider;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;

/**
 * Turns on JPA auditing for {@link AuditedEntity} timestamps.
 *
 * <p>By default Spring Data would take the time from the system clock. Pointing it at a
 * {@link DateTimeProvider} backed by the injected {@link Clock} keeps one source of time for the
 * whole application. This lives in its own configuration class (not on the main application
 * class) so that test slices such as {@code @WebMvcTest} don't need a JPA setup to start.
 */
@Configuration(proxyBeanMethods = false)
@EnableJpaAuditing(dateTimeProviderRef = "auditingDateTimeProvider")
public class JpaAuditingConfig {

	@Bean
	public DateTimeProvider auditingDateTimeProvider(Clock clock) {
		return () -> Optional.of(clock.instant());
	}

}
