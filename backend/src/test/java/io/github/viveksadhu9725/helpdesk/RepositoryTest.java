package io.github.viveksadhu9725.helpdesk;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.time.Instant;

import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

import io.github.viveksadhu9725.helpdesk.common.persistence.JpaAuditingConfig;

/**
 * JPA slice test against a real PostgreSQL (with pgvector) in Docker: entities, repositories,
 * Flyway and JPA auditing, but no web layer and no other beans.
 *
 * <p>The clock is a {@link MutableClock} starting at {@link #START}, so audit timestamps are
 * predictable. Each test runs in a transaction that is rolled back at the end. Like
 * {@link IntegrationTest}, every repository test uses exactly this configuration, so they all
 * share one cached context and one database container.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@DataJpaTest
@ActiveProfiles("test")
@Import({ TestcontainersConfiguration.class, JpaAuditingConfig.class, RepositoryTest.ClockConfiguration.class })
public @interface RepositoryTest {

	Instant START = Instant.parse("2026-01-15T09:30:00Z");

	@TestConfiguration(proxyBeanMethods = false)
	class ClockConfiguration {

		@Bean
		MutableClock clock() {
			return new MutableClock(START);
		}

	}

}
