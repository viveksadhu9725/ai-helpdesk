package io.github.viveksadhu9725.helpdesk.category;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;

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
 * Categories through the real security filter chain and a real database. Tests share the
 * database, so every created category gets a unique name.
 */
@IntegrationTest
class CategoryApiTest {

	private static final String URL = "/api/v1/categories";

	@Autowired
	private MockMvcTester mvc;

	@Autowired
	private TestUsers testUsers;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JsonMapper json;

	// --- reading ---

	@Test
	void everySignedInRoleSeesTheSeededCategoriesSortedByName() {
		for (Role role : Role.values()) {
			var result = get(testUsers.bearer(role), URL);

			assertThat(result).hasStatusOk().hasContentType(MediaType.APPLICATION_JSON);
			List<String> names = names(result);
			assertThat(names).contains("General", "Billing / Fees", "Technical", "Academics", "Facilities", "Account");
			assertThat(names).isSortedAccordingTo(String.CASE_INSENSITIVE_ORDER);
		}
	}

	@Test
	void theListShowsActiveCategoriesUnlessAnAdminAsksForAll() {
		String admin = testUsers.bearer(Role.ADMIN);
		long id = idOf(create(admin, unique("Old"), ""));
		patch(admin, id, Map.of("active", false));

		assertThat(ids(get(testUsers.bearer(Role.CUSTOMER), URL))).doesNotContain(id);
		assertThat(ids(get(admin, URL))).doesNotContain(id);
		assertThat(ids(get(admin, URL + "?all=true"))).contains(id);
	}

	@Test
	void onlyAdminsMayAskForInactiveCategories() {
		for (Role role : List.of(Role.AGENT, Role.CUSTOMER)) {
			assertProblem(get(testUsers.bearer(role), URL + "?all=true"), HttpStatus.FORBIDDEN, "FORBIDDEN");
		}
	}

	@Test
	void requestsWithoutATokenAreUnauthorized() {
		assertProblem(mvc.get().uri(URL).exchange(), HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
	}

	@Test
	void anyoneSignedInCanReadOneCategoryEvenWhenInactive() {
		String admin = testUsers.bearer(Role.ADMIN);
		long id = idOf(create(admin, unique("Read"), "Some text."));
		patch(admin, id, Map.of("active", false));

		var result = get(testUsers.bearer(Role.CUSTOMER), URL + "/" + id);

		assertThat(result).hasStatusOk();
		assertThat(body(result).get("active").asBoolean()).isFalse();
		assertThat(body(result).get("description").asString()).isEqualTo("Some text.");
	}

	@Test
	void anUnknownCategoryIsNotFound() {
		assertProblem(get(testUsers.bearer(Role.CUSTOMER), URL + "/999999999"), HttpStatus.NOT_FOUND, "NOT_FOUND");
	}

	// --- writing ---

	@Test
	void anAdminCreatesACategory() {
		String name = unique("Hostel");

		var result = create(testUsers.bearer(Role.ADMIN), "  " + name + " ", " Rooms and mess food. ");

		assertThat(result).hasStatus(HttpStatus.CREATED);
		JsonNode body = body(result);
		assertThat(result).hasHeader(HttpHeaders.LOCATION, URL + "/" + body.get("id").asLong());
		assertThat(body.get("name").asString()).isEqualTo(name);
		assertThat(body.get("description").asString()).isEqualTo("Rooms and mess food.");
		assertThat(body.get("active").asBoolean()).isTrue();
		assertThat(body.get("createdAt").asString()).isNotBlank();
		assertThat(body.get("updatedAt").asString()).isNotBlank();
	}

	@Test
	void aDuplicateNameInAnyCaseIsAConflict() {
		var result = create(testUsers.bearer(Role.ADMIN), "tEcHnIcAl", "");

		assertProblem(result, HttpStatus.CONFLICT, "CONFLICT");
	}

	@Test
	void invalidFieldsAreValidationErrors() {
		String admin = testUsers.bearer(Role.ADMIN);

		var blank = create(admin, "   ", "");
		var tooLong = create(admin, "n".repeat(61), "d".repeat(501));

		assertProblem(blank, HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
		assertThat(blank).bodyJson().extractingPath("$.errors[0].field").isEqualTo("name");
		assertThat(tooLong).bodyJson()
			.extractingPath("$.errors[*].field")
			.asArray()
			.containsExactlyInAnyOrder("name", "description");
	}

	@Test
	void anAdminRenamesDescribesAndDeactivatesACategory() {
		String admin = testUsers.bearer(Role.ADMIN);
		long id = idOf(create(admin, unique("Before"), "Old text."));
		String newName = unique("After");

		var result = patch(admin, id, Map.of("name", newName, "description", "New text.", "active", false));

		assertThat(result).hasStatusOk();
		assertThat(jdbc.queryForMap("select name, description, active from categories where id = ?", id))
			.containsEntry("name", newName)
			.containsEntry("description", "New text.")
			.containsEntry("active", false);
	}

	@Test
	void renamingToAnotherCategorysNameIsAConflict() {
		String admin = testUsers.bearer(Role.ADMIN);
		long id = idOf(create(admin, unique("Rename"), ""));

		assertProblem(patch(admin, id, Map.of("name", "GENERAL")), HttpStatus.CONFLICT, "CONFLICT");
	}

	@Test
	void aWrongValueTypeInThePatchIsAFieldError() {
		String admin = testUsers.bearer(Role.ADMIN);
		long id = idOf(create(admin, unique("Typed"), ""));

		var result = patch(admin, id, Map.of("active", "yes"));

		assertProblem(result, HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
		assertThat(result).bodyJson().extractingPath("$.errors[0].field").isEqualTo("active");
	}

	@Test
	void patchingAnUnknownCategoryIsNotFound() {
		assertProblem(patch(testUsers.bearer(Role.ADMIN), 999999999L, Map.of("name", unique("X"))),
				HttpStatus.NOT_FOUND, "NOT_FOUND");
	}

	@Test
	void anAdminDeletesAnUnusedCategory() {
		String admin = testUsers.bearer(Role.ADMIN);
		long id = idOf(create(admin, unique("Delete"), ""));

		var result = delete(admin, id);

		assertThat(result).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(jdbc.queryForObject("select count(*) from categories where id = ?", Long.class, id)).isZero();
		assertProblem(delete(admin, id), HttpStatus.NOT_FOUND, "NOT_FOUND");
	}

	@Test
	void agentsAndCustomersCannotChangeCategories() {
		long id = idOf(create(testUsers.bearer(Role.ADMIN), unique("Guarded"), ""));
		for (Role role : List.of(Role.AGENT, Role.CUSTOMER)) {
			String token = testUsers.bearer(role);

			assertProblem(create(token, unique("Nope"), ""), HttpStatus.FORBIDDEN, "FORBIDDEN");
			assertProblem(patch(token, id, Map.of("name", unique("Nope"))), HttpStatus.FORBIDDEN, "FORBIDDEN");
			assertProblem(delete(token, id), HttpStatus.FORBIDDEN, "FORBIDDEN");
		}
	}

	@Test
	void nonAdminsAreRefusedBeforeTheBodyIsValidated() {
		assertProblem(create(testUsers.bearer(Role.CUSTOMER), "", ""), HttpStatus.FORBIDDEN, "FORBIDDEN");
	}

	@Test
	void aFormerAdminsOldTokenCannotChangeCategories() {
		User admin = testUsers.create(Role.ADMIN);
		String token = testUsers.bearer(admin);
		jdbc.update("update users set role = 'AGENT' where id = ?", admin.getId());

		var result = create(token, unique("Stale"), "");

		assertProblem(result, HttpStatus.FORBIDDEN, "FORBIDDEN");
		assertThat(result).bodyJson().extractingPath("$.detail").isEqualTo(AdminAccess.NO_LONGER_ADMIN);
	}

	@Test
	void anAdminChangesOnlyTheCaseOfACategoryName() {
		String admin = testUsers.bearer(Role.ADMIN);
		String name = unique("lower");
		long id = idOf(create(admin, name, ""));

		var result = patch(admin, id, Map.of("name", name.toUpperCase()));

		assertThat(result).hasStatusOk();
		assertThat(jdbc.queryForObject("select name from categories where id = ?", String.class, id))
			.isEqualTo(name.toUpperCase());
	}

	@Test
	void patchTrimsTheNameAndDescription() {
		String admin = testUsers.bearer(Role.ADMIN);
		long id = idOf(create(admin, unique("Trim"), ""));
		String newName = unique("Trimmed");

		assertThat(patch(admin, id, Map.of("name", "  " + newName + " ", "description", " Some text. "))).hasStatusOk();

		assertThat(jdbc.queryForMap("select name, description from categories where id = ?", id))
			.containsEntry("name", newName)
			.containsEntry("description", "Some text.");
	}

	@Test
	void renamingToOnlySpacesIsAValidationError() {
		String admin = testUsers.bearer(Role.ADMIN);
		long id = idOf(create(admin, unique("Spaces"), ""));

		var result = patch(admin, id, Map.of("name", "   "));

		assertProblem(result, HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
		assertThat(result).bodyJson().extractingPath("$.errors[0].field").isEqualTo("name");
	}

	// --- helpers ---

	private MvcTestResult get(String token, String uri) {
		return mvc.get().uri(uri).header(HttpHeaders.AUTHORIZATION, token).exchange();
	}

	private MvcTestResult create(String token, String name, String description) {
		return mvc.post()
			.uri(URL)
			.header(HttpHeaders.AUTHORIZATION, token)
			.contentType(MediaType.APPLICATION_JSON)
			.content(json.writeValueAsString(Map.of("name", name, "description", description)))
			.exchange();
	}

	private MvcTestResult patch(String token, long id, Map<String, ?> body) {
		return mvc.patch()
			.uri(URL + "/{id}", id)
			.header(HttpHeaders.AUTHORIZATION, token)
			.contentType(MediaType.APPLICATION_JSON)
			.content(json.writeValueAsString(body))
			.exchange();
	}

	private MvcTestResult delete(String token, long id) {
		return mvc.delete().uri(URL + "/{id}", id).header(HttpHeaders.AUTHORIZATION, token).exchange();
	}

	private JsonNode body(MvcTestResult result) {
		return json.readTree(result.getResponse().getContentAsByteArray());
	}

	private long idOf(MvcTestResult created) {
		assertThat(created).hasStatus(HttpStatus.CREATED);
		return body(created).get("id").asLong();
	}

	private List<Long> ids(MvcTestResult result) {
		assertThat(result).hasStatusOk();
		return body(result).valueStream().map(category -> category.get("id").asLong()).toList();
	}

	private List<String> names(MvcTestResult result) {
		return body(result).valueStream().map(category -> category.get("name").asString()).toList();
	}

	private static void assertProblem(MvcTestResult result, HttpStatus status, String code) {
		assertThat(result).hasStatus(status).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(result).bodyJson().extractingPath("$.code").isEqualTo(code);
	}

	private static String unique(String prefix) {
		return prefix + " " + UUID.randomUUID().toString().substring(0, 8);
	}

}
