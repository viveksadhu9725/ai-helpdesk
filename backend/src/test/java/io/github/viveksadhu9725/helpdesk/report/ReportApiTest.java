package io.github.viveksadhu9725.helpdesk.report;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import io.github.viveksadhu9725.helpdesk.IntegrationTest;
import io.github.viveksadhu9725.helpdesk.TestUsers;
import io.github.viveksadhu9725.helpdesk.user.Role;
import io.github.viveksadhu9725.helpdesk.user.User;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Who may read the reports, and which periods are refused. The numbers are in ReportNumbersTest. */
@IntegrationTest
class ReportApiTest {

	private static final String SUMMARY = "/api/v1/reports/summary";

	private static final String TREND = "/api/v1/reports/trend";

	@Autowired
	private MockMvcTester mvc;

	@Autowired
	private TestUsers testUsers;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JsonMapper json;

	// --- who ---

	@ParameterizedTest
	@EnumSource(value = Role.class, names = { "AGENT", "ADMIN" })
	void agentsAndAdminsReadBothReports(Role role) {
		String token = testUsers.bearer(role);

		assertThat(get(SUMMARY, token)).hasStatusOk();
		assertThat(get(TREND, token)).hasStatusOk();
	}

	/** Also with a bad period: a customer learns nothing about the parameters. */
	@ParameterizedTest
	@ValueSource(strings = { SUMMARY, TREND, SUMMARY + "?from=yesterday", TREND + "?interval=year" })
	void customersAreRefused(String uri) {
		MvcTestResult result = get(uri, testUsers.bearer(Role.CUSTOMER));

		assertThat(result).hasStatus(HttpStatus.FORBIDDEN);
		assertThat(result).bodyJson().extractingPath("$.code").isEqualTo("FORBIDDEN");
	}

	@ParameterizedTest
	@ValueSource(strings = { SUMMARY, TREND })
	void nobodyReadsThemWithoutAToken(String uri) {
		assertThat(mvc.get().uri(uri)).hasStatus(HttpStatus.UNAUTHORIZED);
	}

	@ParameterizedTest
	@ValueSource(strings = { SUMMARY, TREND })
	void aFormerAgentIsRefusedAlthoughTheTokenStillSaysAgent(String uri) {
		User agent = testUsers.create(Role.AGENT);
		String token = testUsers.bearer(agent);
		jdbc.update("update users set role = 'CUSTOMER' where id = ?", agent.getId());

		assertThat(get(uri, token)).hasStatus(HttpStatus.FORBIDDEN);
	}

	@ParameterizedTest
	@ValueSource(strings = { SUMMARY, TREND })
	void aDisabledAgentIsRefused(String uri) {
		User agent = testUsers.create(Role.AGENT);
		String token = testUsers.bearer(agent);
		jdbc.update("update users set active = false where id = ?", agent.getId());

		assertThat(get(uri, token)).hasStatus(HttpStatus.UNAUTHORIZED);
	}

	// --- periods ---

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			from=2026-12-02T00:00:00Z&to=2026-12-01T00:00:00Z | from     | Must not be after to.
			from=9000-01-01T00:00:00Z                         | from     | Must not be in the future when to is left out.
			from=2025-01-01T00:00:00Z&to=2026-01-02T00:00:01Z | from     | The period must not be longer than 366 days.
			from=2026-12-01                                   | from     | Must be a date and time with a time zone, for example 2026-12-01T00:00:00Z.
			to=1764547200000                                  | to       | Must be a date and time with a time zone, for example 2026-12-01T00:00:00Z.
			from=2026-12-01T00:00:00Z&from=2026-12-02T00:00:00Z | from   | Must be sent only once.
			to=2026-12-01T00:00:00Z&to=2026-12-02T00:00:00Z   | to       | Must be sent only once.
			""")
	void aBadPeriodIsRefusedByBothReports(String query, String field, String message) {
		assertRefused(SUMMARY + "?" + query, field, message);
		assertRefused(TREND + "?" + query, field, message);
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			interval=month             | Must be day or week.
			interval=DAY               | Must be day or week.
			interval=day&interval=week | Must be sent only once.
			""")
	void anUnknownIntervalIsRefused(String query, String message) {
		assertRefused(TREND + "?" + query, "interval", message);
	}

	@Test
	void aPeriodOf366DaysIsAllowed() {
		JsonNode trend = ok(TREND + "?from=2025-01-01T00:00:00Z&to=2026-01-02T00:00:00Z");

		assertThat(trend.get("buckets")).hasSize(366);
	}

	@Test
	void withoutAPeriodBothReportsCoverTheLast30Days() {
		for (JsonNode report : new JsonNode[] { ok(SUMMARY), ok(TREND + "?from=&to=&interval=") }) {
			Instant from = Instant.parse(report.get("from").asString());
			Instant to = Instant.parse(report.get("to").asString());
			assertThat(to).isBetween(Instant.now().minusSeconds(60), Instant.now());
			assertThat(Duration.between(from, to)).isBetween(Duration.ofDays(29), Duration.ofDays(30));
		}
	}

	private void assertRefused(String uri, String field, String message) {
		MvcTestResult result = get(uri, testUsers.bearer(Role.AGENT));
		assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
		JsonNode body = json.readTree(result.getResponse().getContentAsByteArray());
		assertThat(body.get("code").asString()).isEqualTo("VALIDATION_FAILED");
		assertThat(body.get("errors")).hasSize(1);
		assertThat(body.get("errors").get(0).get("field").asString()).isEqualTo(field);
		assertThat(body.get("errors").get(0).get("message").asString()).isEqualTo(message);
	}

	private JsonNode ok(String uri) {
		MvcTestResult result = get(uri, testUsers.bearer(Role.AGENT));
		assertThat(result).hasStatusOk();
		return json.readTree(result.getResponse().getContentAsByteArray());
	}

	private MvcTestResult get(String uri, String token) {
		return mvc.get().uri(uri).header(HttpHeaders.AUTHORIZATION, token).exchange();
	}

}
