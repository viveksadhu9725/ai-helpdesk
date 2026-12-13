package io.github.viveksadhu9725.helpdesk.demo;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import io.github.viveksadhu9725.helpdesk.IntegrationTest;

/**
 * The script that empties the public demo, so it can be filled again. There is no endpoint for
 * this on purpose (see docs/DECISIONS.md): somebody who can run it can already sign in to the
 * database, and a visitor has no way to reach it at all.
 *
 * <p>The script lives outside the backend module, next to the other things run by hand.
 */
@IntegrationTest
class DemoResetScriptTest {

	/** Surefire runs with the module as its working directory, so the repository root is one up. */
	private static final Path SCRIPT = Path.of("..", "scripts", "reset-demo-data.sql");

	private static final List<String> EMPTIED = List.of("users", "refresh_tokens", "tickets", "ticket_comments",
			"ticket_events", "notifications", "app_settings");

	@Autowired
	private JdbcTemplate jdbc;

	/**
	 * Rolled back, because the script does to this database exactly what it is meant to do, and all
	 * the other tests share it.
	 */
	@Test
	@Transactional
	void itEmptiesEverythingPeopleWroteAndNothingElse() throws IOException {
		jdbc.update("""
				insert into users (email, password_hash, full_name, role, created_at, updated_at)
				values ('reset-script@example.com', 'not-a-hash', 'Reset Script', 'CUSTOMER', now(), now())""");
		jdbc.update("update categories set active = false where id = (select min(id) from categories)");
		long migrations = count("flyway_schema_history");

		run(statements());

		assertThat(EMPTIED).allSatisfy(table -> assertThat(count(table)).as(table).isZero());
		assertThat(count("categories")).as("the migrations' categories, which the demo needs").isPositive();
		assertThat(jdbc.queryForObject("select count(*) from categories where not active", Long.class))
			.as("a category switched off during the demo is switched back on")
			.isZero();
		assertThat(count("flyway_schema_history")).as("no migration may ever run a second time")
			.isEqualTo(migrations);
	}

	/** Half a reset would leave a demo nobody can sign in to, so the file has to be one transaction. */
	@Test
	void theScriptIsOneTransaction() throws IOException {
		List<String> statements = statements();

		assertThat(statements).first().asString().isEqualTo("BEGIN");
		assertThat(statements).last().asString().isEqualTo("COMMIT");
	}

	@Test
	void theScriptSaysWhatItDestroysBeforeItDoesIt() throws IOException {
		String text = Files.readString(SCRIPT, StandardCharsets.UTF_8);

		assertThat(text.indexOf("cannot be undone")).isLessThan(text.indexOf("TRUNCATE"));
	}

	/**
	 * Runs everything but BEGIN and COMMIT. A COMMIT here would end the test's own transaction and
	 * really empty the database the other tests share.
	 */
	private void run(List<String> statements) {
		assertThat(statements).anySatisfy(statement -> assertThat(statement).startsWith("TRUNCATE"));
		statements.stream()
			.filter(statement -> !statement.equals("BEGIN") && !statement.equals("COMMIT"))
			.forEach(jdbc::execute);
	}

	/** The script without its comments: what the database would actually be asked to do. */
	private static List<String> statements() throws IOException {
		String sql = Files.readAllLines(SCRIPT, StandardCharsets.UTF_8)
			.stream()
			.filter(line -> !line.stripLeading().startsWith("--"))
			.reduce("", (all, line) -> all + "\n" + line);
		return Arrays.stream(sql.split(";")).map(String::strip).filter(statement -> !statement.isEmpty()).toList();
	}

	private long count(String table) {
		return jdbc.queryForObject("select count(*) from " + table, Long.class);
	}

}
