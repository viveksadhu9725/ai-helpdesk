package io.github.viveksadhu9725.helpdesk;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

	/** Same image as docker-compose.yml, so tests run on the exact database used locally. */
	static final DockerImageName POSTGRES_IMAGE = DockerImageName.parse("pgvector/pgvector:0.8.7-pg17")
		// Tells Testcontainers this image works like the official "postgres" image.
		.asCompatibleSubstituteFor("postgres");

	@Bean
	@ServiceConnection
	PostgreSQLContainer postgresContainer() {
		return new PostgreSQLContainer(POSTGRES_IMAGE);
	}

}
