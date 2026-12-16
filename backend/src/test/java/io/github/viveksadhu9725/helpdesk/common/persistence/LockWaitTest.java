package io.github.viveksadhu9725.helpdesk.common.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import tools.jackson.databind.json.JsonMapper;

import io.github.viveksadhu9725.helpdesk.IntegrationTest;
import io.github.viveksadhu9725.helpdesk.TestUsers;
import io.github.viveksadhu9725.helpdesk.user.Role;

/**
 * A request that wants a row somebody else is holding must be answered, not left hanging.
 *
 * <p>PostgreSQL waits for a lock for ever by default. Without a {@code lock_timeout} this request
 * would sit there until the five-minute socket timeout killed the connection, and the caller would
 * get a dead connection instead of an answer. The real setting is ten seconds; this test asks for a
 * much shorter one so that proving the point does not take ten seconds.
 */
@IntegrationTest
@TestPropertySource(properties = "spring.datasource.hikari.data-source-properties.options=-c lock_timeout=400")
class LockWaitTest {

	private static final String URL = "/api/v1/categories";

	@Autowired
	private MockMvcTester mvc;

	@Autowired
	private TestUsers testUsers;

	@Autowired
	private DataSource dataSource;

	@Autowired
	private JsonMapper json;

	@Test
	void aRequestForALockedRowIsAnsweredRatherThanLeftHanging() throws Exception {
		String admin = testUsers.bearer(Role.ADMIN);
		long id = createCategory(admin);

		// A second connection holds the row, as another request mid-change would.
		try (Connection holder = dataSource.getConnection()) {
			holder.setAutoCommit(false);
			try (Statement statement = holder.createStatement()) {
				statement.execute("select id from categories where id = " + id + " for update");
			}

			Instant start = Instant.now();
			MvcTestResult result = rename(admin, id);
			Duration waited = Duration.between(start, Instant.now());

			assertThat(result).hasStatus(HttpStatus.CONFLICT);
			assertThat(result).bodyJson().extractingPath("$.code").isEqualTo("CONFLICT");
			assertThat(result).bodyJson()
				.extractingPath("$.detail")
				.asString()
				.contains("Someone else is changing this right now");
			assertThat(waited).as("it gave up waiting instead of hanging").isLessThan(Duration.ofSeconds(30));

			holder.rollback();
		}
	}

	/** With nobody holding the row, the very same request succeeds - so the 409 above is the lock. */
	@Test
	void theSameRequestSucceedsWhenNobodyIsHoldingTheRow() throws Exception {
		String admin = testUsers.bearer(Role.ADMIN);

		assertThat(rename(admin, createCategory(admin))).hasStatusOk();
	}

	private long createCategory(String admin) throws Exception {
		MvcTestResult created = mvc.post()
			.uri(URL)
			.header(HttpHeaders.AUTHORIZATION, admin)
			.contentType(MediaType.APPLICATION_JSON)
			.content(json.writeValueAsString(Map.of("name", "Locking " + UUID.randomUUID(), "description", "")))
			.exchange();
		assertThat(created).hasStatus(HttpStatus.CREATED);
		return json.readTree(created.getResponse().getContentAsByteArray()).get("id").asLong();
	}

	private MvcTestResult rename(String admin, long id) throws Exception {
		return mvc.patch()
			.uri(URL + "/{id}", id)
			.header(HttpHeaders.AUTHORIZATION, admin)
			.contentType(MediaType.APPLICATION_JSON)
			.content(json.writeValueAsString(Map.of("name", "Renamed " + UUID.randomUUID())))
			.exchange();
	}

}
