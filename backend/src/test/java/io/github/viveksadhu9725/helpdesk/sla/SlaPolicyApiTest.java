package io.github.viveksadhu9725.helpdesk.sla;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import io.github.viveksadhu9725.helpdesk.IntegrationTest;
import io.github.viveksadhu9725.helpdesk.TestUsers;
import io.github.viveksadhu9725.helpdesk.user.AdminAccess;
import io.github.viveksadhu9725.helpdesk.user.Role;
import io.github.viveksadhu9725.helpdesk.user.User;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * SLA policies through the real security filter chain and a real database. Tests that change a
 * policy put the seeded values back afterwards, because the database is shared.
 */
@IntegrationTest
class SlaPolicyApiTest {

	private static final String URL = "/api/v1/sla-policies";

	@Autowired
	private MockMvcTester mvc;

	@Autowired
	private TestUsers testUsers;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JsonMapper json;

	private List<Map<String, Object>> policiesBefore;

	@BeforeEach
	void rememberPolicies() {
		policiesBefore = jdbc.queryForList("select priority, first_response_minutes, resolution_minutes from sla_policies");
	}

	@AfterEach
	void restorePolicies() {
		for (Map<String, Object> row : policiesBefore) {
			jdbc.update("update sla_policies set first_response_minutes = ?, resolution_minutes = ? where priority = ?",
					row.get("first_response_minutes"), row.get("resolution_minutes"), row.get("priority"));
		}
	}

	@Test
	void everySignedInRoleReadsAllFourPoliciesFromLowToUrgent() {
		for (Role role : Role.values()) {
			var result = get(testUsers.bearer(role));

			assertThat(result).hasStatusOk();
			JsonNode body = body(result);
			assertThat(body.valueStream().map(policy -> policy.get("priority").asString()).toList())
				.containsExactly("LOW", "MEDIUM", "HIGH", "URGENT");
			assertThat(body.get(3).get("firstResponseMinutes").asInt()).isEqualTo(30);
			assertThat(body.get(3).get("resolutionMinutes").asInt()).isEqualTo(240);
			assertThat(body.get(3).get("updatedAt").asString()).isNotBlank();
		}
	}

	@Test
	void requestsWithoutATokenAreUnauthorized() {
		var result = mvc.get().uri(URL).exchange();

		assertThat(result).hasStatus(HttpStatus.UNAUTHORIZED);
	}

	@Test
	void anAdminChangesAPolicy() {
		var result = put(testUsers.bearer(Role.ADMIN), "LOW", Map.of("firstResponseMinutes", 600,
				"resolutionMinutes", 2880));

		assertThat(result).hasStatusOk();
		assertThat(body(result).get("priority").asString()).isEqualTo("LOW");
		assertThat(body(result).get("firstResponseMinutes").asInt()).isEqualTo(600);
		assertThat(jdbc.queryForMap("select first_response_minutes, resolution_minutes from sla_policies"
				+ " where priority = 'LOW'"))
			.containsEntry("first_response_minutes", 600)
			.containsEntry("resolution_minutes", 2880);
	}

	@Test
	void aFirstResponseThatIsNotBeforeTheResolutionIsRefused() {
		var result = put(testUsers.bearer(Role.ADMIN), "LOW", Map.of("firstResponseMinutes", 600,
				"resolutionMinutes", 600));

		assertProblem(result, HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
		assertThat(result).bodyJson().extractingPath("$.errors[0].field").isEqualTo("firstResponseMinutes");
	}

	@Test
	void minutesMustBePositiveAtMostSixtyDaysAndPresent() {
		String admin = testUsers.bearer(Role.ADMIN);

		var zero = put(admin, "LOW", Map.of("firstResponseMinutes", 0, "resolutionMinutes", 600));
		var tooLong = put(admin, "LOW", Map.of("firstResponseMinutes", 60, "resolutionMinutes", 86401));
		var missing = put(admin, "LOW", Map.of("firstResponseMinutes", 60));
		var text = put(admin, "LOW", Map.of("firstResponseMinutes", "soon", "resolutionMinutes", 600));

		assertThat(fields(zero)).containsExactly("firstResponseMinutes");
		assertThat(fields(tooLong)).containsExactly("resolutionMinutes");
		assertThat(fields(missing)).containsExactly("resolutionMinutes");
		assertThat(fields(text)).containsExactly("firstResponseMinutes");
	}

	@Test
	void decimalAndHugeMinutesAreFieldErrorsInsteadOfBeingCutOrMisread() {
		String admin = testUsers.bearer(Role.ADMIN);

		var decimal = put(admin, "LOW", Map.of("firstResponseMinutes", 90.9, "resolutionMinutes", 600));
		var huge = put(admin, "LOW", Map.of("firstResponseMinutes", 60, "resolutionMinutes", 99999999999L));

		assertThat(fields(decimal)).containsExactly("firstResponseMinutes");
		assertThat(fields(huge)).containsExactly("resolutionMinutes");
		assertThat(huge).bodyJson().extractingPath("$.errors[0].message").isEqualTo("Is out of range.");
	}

	@Test
	void anUnknownPriorityIsAValidationError() {
		var result = put(testUsers.bearer(Role.ADMIN), "CRITICAL", Map.of("firstResponseMinutes", 10,
				"resolutionMinutes", 20));

		assertProblem(result, HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
		assertThat(result).bodyJson().extractingPath("$.errors[0].field").isEqualTo("priority");
		assertThat(result).bodyJson()
			.extractingPath("$.errors[0].message")
			.isEqualTo("Must be one of: LOW, MEDIUM, HIGH, URGENT.");
	}

	@Test
	void agentsAndCustomersCannotChangePolicies() {
		for (Role role : List.of(Role.AGENT, Role.CUSTOMER)) {
			var result = put(testUsers.bearer(role), "LOW", Map.of("firstResponseMinutes", 1, "resolutionMinutes", 2));

			assertProblem(result, HttpStatus.FORBIDDEN, "FORBIDDEN");
		}
		assertThat(jdbc.queryForObject("select first_response_minutes from sla_policies where priority = 'LOW'",
				Integer.class))
			.isEqualTo(1440);
	}

	@Test
	void aFormerAdminsOldTokenCannotChangePolicies() {
		User admin = testUsers.create(Role.ADMIN);
		String token = testUsers.bearer(admin);
		jdbc.update("update users set active = false where id = ?", admin.getId());

		var result = put(token, "LOW", Map.of("firstResponseMinutes", 1, "resolutionMinutes", 2));

		assertProblem(result, HttpStatus.FORBIDDEN, "FORBIDDEN");
		assertThat(result).bodyJson().extractingPath("$.detail").isEqualTo(AdminAccess.NO_LONGER_ADMIN);
	}

	@Test
	void nonAdminsAreRefusedBeforeTheBodyOrPriorityIsChecked() {
		String customer = testUsers.bearer(Role.CUSTOMER);

		assertProblem(put(customer, "LOW", Map.of()), HttpStatus.FORBIDDEN, "FORBIDDEN");
		assertProblem(put(customer, "CRITICAL", Map.of("firstResponseMinutes", 1, "resolutionMinutes", 2)),
				HttpStatus.FORBIDDEN, "FORBIDDEN");
	}

	private MvcTestResult get(String token) {
		return mvc.get().uri(URL).header(HttpHeaders.AUTHORIZATION, token).exchange();
	}

	private MvcTestResult put(String token, String priority, Map<String, ?> body) {
		return mvc.put()
			.uri(URL + "/" + priority)
			.header(HttpHeaders.AUTHORIZATION, token)
			.contentType(MediaType.APPLICATION_JSON)
			.content(json.writeValueAsString(body))
			.exchange();
	}

	private JsonNode body(MvcTestResult result) {
		return json.readTree(result.getResponse().getContentAsByteArray());
	}

	private List<String> fields(MvcTestResult result) {
		assertProblem(result, HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
		return body(result).get("errors").valueStream().map(error -> error.get("field").asString()).toList();
	}

	private static void assertProblem(MvcTestResult result, HttpStatus status, String code) {
		assertThat(result).hasStatus(status).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(result).bodyJson().extractingPath("$.code").isEqualTo(code);
	}

}
