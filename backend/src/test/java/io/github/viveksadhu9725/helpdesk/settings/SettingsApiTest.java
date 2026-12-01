package io.github.viveksadhu9725.helpdesk.settings;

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
 * Settings through the real security filter chain and a real database. Each test starts from the
 * defaults: the stored settings are removed afterwards, because the database is shared.
 */
@IntegrationTest
class SettingsApiTest {

	private static final String URL = "/api/v1/settings";

	@Autowired
	private MockMvcTester mvc;

	@Autowired
	private TestUsers testUsers;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JsonMapper json;

	@Autowired
	private SettingsService settingsService;

	@BeforeEach
	@AfterEach
	void restoreDefaults() {
		jdbc.update("delete from app_settings");
	}

	@Test
	void anAdminListsEverySettingWithItsDefault() {
		var result = get(testUsers.bearer(Role.ADMIN), URL);

		assertThat(result).hasStatusOk();
		JsonNode body = body(result);
		assertThat(body.valueStream().map(setting -> setting.get("key").asString()).toList())
			.containsExactly("ai.auto_apply_classification", "ticket.auto_close_days", "ticket.reopen_window_days");
		JsonNode autoClose = body.get(1);
		assertThat(autoClose.get("type").asString()).isEqualTo("INTEGER");
		assertThat(autoClose.get("value").isInt()).isTrue();
		assertThat(autoClose.get("value").asInt()).isEqualTo(3);
		assertThat(autoClose.get("defaultValue").asInt()).isEqualTo(3);
		assertThat(autoClose.get("overridden").asBoolean()).isFalse();
		assertThat(autoClose.get("min").asInt()).isEqualTo(1);
		assertThat(autoClose.get("max").asInt()).isEqualTo(30);
		assertThat(body.get(0).get("value").isBoolean()).isTrue();
	}

	@Test
	void anAdminChangesABooleanSettingWithAJsonBoolean() {
		User admin = testUsers.create(Role.ADMIN);

		var result = put(testUsers.bearer(admin), "ai.auto_apply_classification", Map.of("value", true));

		assertThat(result).hasStatusOk();
		JsonNode body = body(result);
		assertThat(body.get("value").asBoolean()).isTrue();
		assertThat(body.get("overridden").asBoolean()).isTrue();
		assertThat(body.get("updatedBy").asLong()).isEqualTo(admin.getId());
		assertThat(body.get("updatedAt").asString()).isNotBlank();
		assertThat(settingsService.getBoolean(SettingKey.AUTO_APPLY_CLASSIFICATION)).isTrue();
	}

	@Test
	void anAdminChangesANumberSettingAndReadsItBack() {
		String admin = testUsers.bearer(Role.ADMIN);

		assertThat(put(admin, "ticket.auto_close_days", Map.of("value", 5))).hasStatusOk();
		assertThat(put(admin, "ticket.reopen_window_days", Map.of("value", "14"))).hasStatusOk();

		var result = get(admin, URL + "/ticket.auto_close_days");
		assertThat(result).hasStatusOk();
		assertThat(body(result).get("value").isInt()).isTrue();
		assertThat(body(result).get("value").asInt()).isEqualTo(5);
		assertThat(jdbc.queryForObject("select value from app_settings where key = 'ticket.reopen_window_days'",
				String.class))
			.isEqualTo("14");
		assertThat(settingsService.getInt(SettingKey.AUTO_CLOSE_DAYS)).isEqualTo(5);
	}

	@Test
	void changingASettingAgainReplacesTheStoredValue() {
		String admin = testUsers.bearer(Role.ADMIN);

		put(admin, "ticket.auto_close_days", Map.of("value", 5));
		put(admin, "ticket.auto_close_days", Map.of("value", 9));

		assertThat(jdbc.queryForObject("select count(*) from app_settings where key = 'ticket.auto_close_days'",
				Long.class))
			.isEqualTo(1);
		assertThat(settingsService.getInt(SettingKey.AUTO_CLOSE_DAYS)).isEqualTo(9);
	}

	@Test
	void invalidValuesAreFieldErrors() {
		String admin = testUsers.bearer(Role.ADMIN);

		for (var invalid : List.of(put(admin, "ticket.auto_close_days", Map.of("value", 31)),
				put(admin, "ticket.auto_close_days", Map.of("value", "abc")),
				put(admin, "ticket.auto_close_days", Map.of("value", 2.5)),
				put(admin, "ai.auto_apply_classification", Map.of("value", "yes")),
				put(admin, "ai.auto_apply_classification", Map.of()))) {
			assertProblem(invalid, HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
			assertThat(invalid).bodyJson().extractingPath("$.errors[0].field").isEqualTo("value");
		}
		assertThat(jdbc.queryForObject("select count(*) from app_settings where key in"
				+ " ('ticket.auto_close_days', 'ai.auto_apply_classification')", Long.class))
			.isZero();
	}

	@Test
	void unknownKeysAreNotFound() {
		String admin = testUsers.bearer(Role.ADMIN);

		assertProblem(get(admin, URL + "/ticket.colour"), HttpStatus.NOT_FOUND, "NOT_FOUND");
		assertProblem(put(admin, "ticket.colour", Map.of("value", "red")), HttpStatus.NOT_FOUND, "NOT_FOUND");
	}

	@Test
	void agentsAndCustomersCannotReadOrChangeSettings() {
		for (Role role : List.of(Role.AGENT, Role.CUSTOMER)) {
			String token = testUsers.bearer(role);

			assertProblem(get(token, URL), HttpStatus.FORBIDDEN, "FORBIDDEN");
			assertProblem(get(token, URL + "/ticket.auto_close_days"), HttpStatus.FORBIDDEN, "FORBIDDEN");
			assertProblem(put(token, "ticket.auto_close_days", Map.of("value", 5)), HttpStatus.FORBIDDEN, "FORBIDDEN");
		}
	}

	@Test
	void requestsWithoutATokenAreUnauthorized() {
		assertProblem(mvc.get().uri(URL).exchange(), HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
	}

	@Test
	void aFormerAdminsOldTokenCannotChangeSettings() {
		User admin = testUsers.create(Role.ADMIN);
		String token = testUsers.bearer(admin);
		jdbc.update("update users set role = 'CUSTOMER' where id = ?", admin.getId());

		var result = put(token, "ticket.auto_close_days", Map.of("value", 5));

		assertProblem(result, HttpStatus.FORBIDDEN, "FORBIDDEN");
		assertThat(result).bodyJson().extractingPath("$.detail").isEqualTo(AdminAccess.NO_LONGER_ADMIN);
		assertThat(settingsService.getInt(SettingKey.AUTO_CLOSE_DAYS)).isEqualTo(3);
	}

	@Test
	void nonAdminsAreRefusedBeforeTheKeyOrBodyIsChecked() {
		String customer = testUsers.bearer(Role.CUSTOMER);

		assertProblem(put(customer, "ticket.auto_close_days", Map.of()), HttpStatus.FORBIDDEN, "FORBIDDEN");
		assertProblem(put(customer, "ticket.colour", Map.of("value", "red")), HttpStatus.FORBIDDEN, "FORBIDDEN");
		assertProblem(get(customer, URL + "/ticket.colour"), HttpStatus.FORBIDDEN, "FORBIDDEN");
	}

	@Test
	void anObjectAsTheValueIsAFieldError() {
		var result = put(testUsers.bearer(Role.ADMIN), "ticket.auto_close_days", Map.of("value", Map.of("days", 5)));

		assertProblem(result, HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
		assertThat(result).bodyJson().extractingPath("$.errors[0].field").isEqualTo("value");
		assertThat(result).bodyJson()
			.extractingPath("$.errors[0].message")
			.isEqualTo("Must be a single value, not an object or a list.");
	}

	private MvcTestResult get(String token, String uri) {
		return mvc.get().uri(uri).header(HttpHeaders.AUTHORIZATION, token).exchange();
	}

	private MvcTestResult put(String token, String key, Map<String, ?> body) {
		return mvc.put()
			.uri(URL + "/" + key)
			.header(HttpHeaders.AUTHORIZATION, token)
			.contentType(MediaType.APPLICATION_JSON)
			.content(json.writeValueAsString(body))
			.exchange();
	}

	private JsonNode body(MvcTestResult result) {
		return json.readTree(result.getResponse().getContentAsByteArray());
	}

	private static void assertProblem(MvcTestResult result, HttpStatus status, String code) {
		assertThat(result).hasStatus(status).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(result).bodyJson().extractingPath("$.code").isEqualTo(code);
	}

}
