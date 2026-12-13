package io.github.viveksadhu9725.helpdesk;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;

import com.zaxxer.hikari.HikariDataSource;

/**
 * The connection pool of a deployment, and what happens when the database goes away under it.
 *
 * <p>A hosted database on a free plan suspends itself after a few minutes without a query and drops
 * every connection it was holding. The next request has to wake it up again, which takes seconds,
 * and it must then succeed rather than fail once before the application works again.
 *
 * <p>Two different things are checked here, and they are worth telling apart. The first test is
 * behaviour: it kills the connections of the pool this test context runs with - the test profile's
 * own, with Hikari's defaults - and proves the pool replaces a dead connection inside one request.
 * That mechanism is the same whatever the numbers are. The rest read the numbers a deployment
 * actually uses out of application-prod.yml, which no test context loads, so they check the
 * settings and not their effect.
 */
@IntegrationTest
class DatabasePoolTest {

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private DataSource dataSource;

	/** Surefire runs with the module as its working directory, so the repository root is one up. */
	private static final Path BLUEPRINT = Path.of("..", "render.yaml");

	/**
	 * Cuts every connection of the pool from the database's side, which is what a database that
	 * suspends itself does, and then simply asks a question again. The pool has to notice the dead
	 * connection, throw it away and open a new one, inside that one request.
	 *
	 * <p>The pause is the point of the test, not padding. Hikari hands out a connection without
	 * checking it when it came back to the pool less than half a second ago, on the grounds that
	 * nothing can have happened to it that quickly. Without the pause the query fails with
	 * "terminating connection due to administrator command", which is exactly what a user would see
	 * if the database went away in that half second. A suspended database has been idle for minutes,
	 * so a second here is the honest version of it.
	 */
	@Test
	void aQueryAfterTheDatabaseDroppedEveryConnectionStillSucceeds() throws SQLException, InterruptedException {
		jdbc.queryForObject("select 1", Integer.class);

		int killed = dropEveryConnectionOfThePool();
		Thread.sleep(1_000);

		assertThat(killed).as("the pool had connections to drop").isPositive();
		assertThat(jdbc.queryForObject("select count(*) from users", Long.class)).isNotNull();
	}

	/**
	 * The deployment's own number lives in render.yaml, not here, so this checks the relationship
	 * rather than the value: whatever the blueprint asks a hosted database for, it is never more
	 * than the fallback, and the fallback is already small.
	 */
	@Test
	void theDeploymentNeverAsksForABiggerPoolThanTheDefault() throws IOException {
		int fallback = Integer.parseInt(deploymentSetting("spring.datasource.hikari.maximum-pool-size"));

		assertThat(fallback).as("the default when DB_POOL_SIZE is not set").isEqualTo(10);
		assertThat(blueprintPoolSize()).as("what render.yaml asks the hosted database for")
			.isPositive()
			.isLessThanOrEqualTo(fallback);
	}

	/** An idle connection is useless once the database has suspended itself, and keeps it awake. */
	@Test
	void theDeploymentKeepsNoConnectionOpenWhileNothingHappens() throws IOException {
		assertThat(deploymentSetting("spring.datasource.hikari.minimum-idle")).isEqualTo("0");
	}

	/** Seconds, because this wait includes starting a database that is asleep. */
	@Test
	void aRequestWaitsLongEnoughForADatabaseThatHasToWakeUp() throws IOException {
		assertThat(deploymentSetting("spring.datasource.hikari.connection-timeout")).isEqualTo("30000");
		assertThat(deploymentSetting("spring.datasource.hikari.data-source-properties.connectTimeout"))
			.isEqualTo("20");
	}

	/**
	 * Checking a connection has to be much quicker than waiting for one. Otherwise finding out that
	 * a connection is dead would use up the whole budget the request has for getting a live one.
	 */
	@Test
	void theCheckBeforeHandingOutAConnectionIsFarShorterThanTheWaitForOne() throws IOException {
		int validation = Integer.parseInt(deploymentSetting("spring.datasource.hikari.validation-timeout"));
		int connection = Integer.parseInt(deploymentSetting("spring.datasource.hikari.connection-timeout"));

		assertThat(validation).isLessThan(connection / 2);
	}

	/**
	 * Ends every session of this database except its own, from a connection that is not in the pool.
	 *
	 * @return how many sessions were ended
	 */
	private int dropEveryConnectionOfThePool() throws SQLException {
		HikariDataSource pool = (HikariDataSource) dataSource;
		try (Connection outside = DriverManager.getConnection(pool.getJdbcUrl(), pool.getUsername(),
				pool.getPassword()); Statement statement = outside.createStatement()) {
			int killed = 0;
			var killedSessions = statement.executeQuery("""
					select pg_terminate_backend(pid) from pg_stat_activity
					where datname = current_database() and pid <> pg_backend_pid()""");
			while (killedSessions.next()) {
				killed++;
			}
			return killed;
		}
	}

	/** DB_POOL_SIZE as render.yaml sets it. */
	private static int blueprintPoolSize() throws IOException {
		List<String> lines = Files.readAllLines(BLUEPRINT, StandardCharsets.UTF_8);
		for (int line = 0; line < lines.size() - 1; line++) {
			if (lines.get(line).strip().equals("- key: DB_POOL_SIZE")) {
				return Integer.parseInt(lines.get(line + 1).strip().replace("value:", "").replace("\"", "").strip());
			}
		}
		throw new AssertionError("render.yaml no longer sets DB_POOL_SIZE");
	}

	/**
	 * The value a deployment uses: application-prod.yml, with application.yml behind it, and
	 * nothing else. The shell's own variables and the JVM's system properties are taken out, or a
	 * DB_POOL_SIZE left over in somebody's terminal would decide what this test reads.
	 */
	private static String deploymentSetting(String property) throws IOException {
		StandardEnvironment environment = new StandardEnvironment();
		environment.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
		environment.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
		for (String file : new String[] { "application-prod.yml", "application.yml" }) {
			new YamlPropertySourceLoader().load(file, new ClassPathResource(file))
				.forEach(environment.getPropertySources()::addLast);
		}
		return environment.getProperty(property);
	}

}
