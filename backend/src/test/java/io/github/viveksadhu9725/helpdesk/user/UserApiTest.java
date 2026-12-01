package io.github.viveksadhu9725.helpdesk.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import io.github.viveksadhu9725.helpdesk.IntegrationTest;
import io.github.viveksadhu9725.helpdesk.auth.JwtService;
import io.github.viveksadhu9725.helpdesk.user.dto.UpdateUserRequest;
import jakarta.servlet.http.Cookie;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * User administration through the real security filter chain and a real database. Every test
 * creates its own users; searches use a unique marker in the names so other tests' users in the
 * shared database don't change the counts.
 */
@IntegrationTest
class UserApiTest {

	private static final String PASSWORD = "Secret-pass-2026";

	private static final String COOKIE = "helpdesk_refresh";

	@Autowired
	private MockMvcTester mvc;

	@Autowired
	private UserRepository users;

	@Autowired
	private PasswordEncoder passwordEncoder;

	@Autowired
	private JwtService jwtService;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JsonMapper json;

	@Autowired
	private UserController userController;

	@AfterEach
	void clearSecurityContext() {
		SecurityContextHolder.clearContext();
	}

	// --- access rules ---

	@Test
	void agentsAndCustomersGetForbiddenOnEveryEndpoint() {
		User target = newUser(Role.CUSTOMER, "Target");
		for (Role role : List.of(Role.AGENT, Role.CUSTOMER)) {
			String token = tokenFor(newUser(role, "Caller"));

			assertForbidden(mvc.get().uri("/api/v1/users").header(HttpHeaders.AUTHORIZATION, token).exchange());
			assertForbidden(mvc.get()
				.uri("/api/v1/users/{id}", target.getId())
				.header(HttpHeaders.AUTHORIZATION, token)
				.exchange());
			assertForbidden(post(token, Map.of("email", uniqueEmail(), "fullName", "X", "role", "ADMIN", "password",
					PASSWORD)));
			assertForbidden(patch(token, target.getId(), Map.of("role", "ADMIN")));
		}
	}

	@Test
	void nonAdminsAreRefusedBeforeTheBodyIsValidated() {
		String token = tokenFor(newUser(Role.CUSTOMER, "Caller"));

		assertForbidden(post(token, Map.of("email", "not-an-email")));
	}

	@Test
	void requestsWithoutATokenAreUnauthorized() {
		var result = mvc.get().uri("/api/v1/users").exchange();

		assertProblem(result, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
		assertThat(result).hasHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
	}

	@Test
	void theControllerRefusesNonAdminsEvenWithoutTheUrlRule() {
		// Calls the controller bean directly, past the URL rule, to prove @PreAuthorize on its own.
		Jwt jwt = Jwt.withTokenValue("t").header("alg", "HS256").subject("1").claim("role", "AGENT").build();
		SecurityContextHolder.getContext()
			.setAuthentication(new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority("ROLE_AGENT"))));

		assertThatExceptionOfType(AccessDeniedException.class)
			.isThrownBy(() -> userController.update(1L, new UpdateUserRequest(null, Role.ADMIN, null), jwt));
		assertThatExceptionOfType(AccessDeniedException.class).isThrownBy(() -> userController.get(1L, jwt));
	}

	// --- create ---

	@Test
	void anAdminCreatesAnAgentWhoCanThenLogIn() {
		String admin = tokenFor(newUser(Role.ADMIN, "Admin"));
		String email = uniqueEmail();

		var result = post(admin,
				Map.of("email", " " + email.toUpperCase() + " ", "fullName", "  Ravi Kumar ", "role", "AGENT",
						"password", PASSWORD));

		assertThat(result).hasStatus(HttpStatus.CREATED).hasContentType(MediaType.APPLICATION_JSON);
		JsonNode body = body(result);
		assertThat(result).hasHeader(HttpHeaders.LOCATION, "/api/v1/users/" + body.get("id").asLong());
		assertThat(body.get("email").asString()).isEqualTo(email);
		assertThat(body.get("fullName").asString()).isEqualTo("Ravi Kumar");
		assertThat(body.get("role").asString()).isEqualTo("AGENT");
		assertThat(body.get("active").asBoolean()).isTrue();
		assertThat(body.get("createdAt").asString()).isNotBlank();
		assertThat(body.has("passwordHash")).isFalse();
		assertThat(login(email, PASSWORD)).hasStatusOk().bodyJson().extractingPath("$.user.role").isEqualTo("AGENT");
	}

	@Test
	void createRejectsInvalidFields() {
		String admin = tokenFor(newUser(Role.ADMIN, "Admin"));

		var result = post(admin, Map.of("email", "not-an-email", "fullName", " "));

		assertProblem(result, HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
		assertThat(result).bodyJson()
			.extractingPath("$.errors[*].field")
			.asArray()
			.contains("email", "fullName", "role", "password");
	}

	@Test
	void createRejectsAWeakPassword() {
		String admin = tokenFor(newUser(Role.ADMIN, "Admin"));

		var result = post(admin, Map.of("email", uniqueEmail(), "fullName", "Ravi", "role", "AGENT", "password",
				"password"));

		assertProblem(result, HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
		assertThat(result).bodyJson()
			.extractingPath("$.errors[0].message")
			.isEqualTo("Password must contain at least one digit.");
	}

	@Test
	void createRejectsAnUnknownRole() {
		String admin = tokenFor(newUser(Role.ADMIN, "Admin"));

		var result = post(admin, Map.of("email", uniqueEmail(), "fullName", "Ravi", "role", "ROOT", "password",
				PASSWORD));

		assertProblem(result, HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
	}

	@Test
	void createRejectsATakenEmail() {
		String admin = tokenFor(newUser(Role.ADMIN, "Admin"));
		User existing = newUser(Role.CUSTOMER, "Existing");

		var result = post(admin, Map.of("email", existing.getEmail().toUpperCase(), "fullName", "Ravi", "role",
				"AGENT", "password", PASSWORD));

		assertProblem(result, HttpStatus.CONFLICT, "CONFLICT");
		assertThat(result).bodyJson().extractingPath("$.detail").isEqualTo("An account with this email already exists");
	}

	// --- get ---

	@Test
	void anAdminGetsOneUser() {
		String admin = tokenFor(newUser(Role.ADMIN, "Admin"));
		User agent = newUser(Role.AGENT, "Agent Smith");

		var result = mvc.get().uri("/api/v1/users/{id}", agent.getId()).header(HttpHeaders.AUTHORIZATION, admin).exchange();

		assertThat(result).hasStatusOk().bodyJson().extractingPath("$.fullName").isEqualTo("Agent Smith");
	}

	@Test
	void anUnknownIdIsNotFound() {
		String admin = tokenFor(newUser(Role.ADMIN, "Admin"));

		assertProblem(mvc.get().uri("/api/v1/users/{id}", Long.MAX_VALUE).header(HttpHeaders.AUTHORIZATION, admin).exchange(),
				HttpStatus.NOT_FOUND, "NOT_FOUND");
		assertProblem(patch(admin, Long.MAX_VALUE, Map.of("fullName", "X")), HttpStatus.NOT_FOUND, "NOT_FOUND");
	}

	// --- list ---

	@Test
	void listIsPagedWithTotals() {
		String admin = tokenFor(newUser(Role.ADMIN, "Admin"));
		String marker = marker();
		for (int i = 0; i < 3; i++) {
			newUser(Role.CUSTOMER, marker + " " + i);
		}

		JsonNode first = body(list(admin, "q=" + marker + "&size=2&page=0"));
		JsonNode second = body(list(admin, "q=" + marker + "&size=2&page=1"));

		assertThat(first.get("content")).hasSize(2);
		assertThat(first.get("page").asInt()).isZero();
		assertThat(first.get("size").asInt()).isEqualTo(2);
		assertThat(first.get("totalElements").asLong()).isEqualTo(3);
		assertThat(first.get("totalPages").asInt()).isEqualTo(2);
		assertThat(second.get("content")).hasSize(1);
		assertThat(second.get("page").asInt()).isEqualTo(1);
	}

	@Test
	void listIsNewestFirstByDefault() {
		String admin = tokenFor(newUser(Role.ADMIN, "Admin"));
		String marker = marker();
		User older = newUser(Role.CUSTOMER, marker + " older");
		User newer = newUser(Role.CUSTOMER, marker + " newer");

		assertThat(ids(list(admin, "q=" + marker))).containsExactly(newer.getId(), older.getId());
	}

	@Test
	void listFiltersByRoleAndActive() {
		String admin = tokenFor(newUser(Role.ADMIN, "Admin"));
		String marker = marker();
		User activeAgent = newUser(Role.AGENT, marker + " active agent");
		User disabledAgent = newUser(Role.AGENT, marker + " disabled agent");
		disabledAgent.deactivate();
		users.save(disabledAgent);
		User customer = newUser(Role.CUSTOMER, marker + " customer");

		assertThat(ids(list(admin, "q=" + marker + "&role=AGENT"))).containsExactlyInAnyOrder(activeAgent.getId(),
				disabledAgent.getId());
		assertThat(ids(list(admin, "q=" + marker + "&role=AGENT&active=true"))).containsExactly(activeAgent.getId());
		assertThat(ids(list(admin, "q=" + marker + "&active=false"))).containsExactly(disabledAgent.getId());
		assertThat(ids(list(admin, "q=" + marker + "&role=CUSTOMER"))).containsExactly(customer.getId());
	}

	@Test
	void searchMatchesEmailOrNameIgnoringCase() {
		String admin = tokenFor(newUser(Role.ADMIN, "Admin"));
		String marker = marker();
		User byName = newUser(Role.CUSTOMER, "Asha " + marker);
		User byEmail = users.save(new User(marker + "@example.com", "hash", "Someone Else", Role.CUSTOMER));

		assertThat(ids(list(admin, "q=" + marker.toUpperCase()))).containsExactlyInAnyOrder(byName.getId(),
				byEmail.getId());
	}

	@Test
	void searchTreatsWildcardsLiterally() {
		String admin = tokenFor(newUser(Role.ADMIN, "Admin"));
		String marker = marker();
		User withPercent = newUser(Role.CUSTOMER, marker + " 100% sure");
		newUser(Role.CUSTOMER, marker + " 100 sure");

		assertThat(ids(list(admin, "q=" + marker + " 100%"))).containsExactly(withPercent.getId());
		assertThat(ids(list(admin, "q=" + marker + "_"))).isEmpty();
	}

	@Test
	void listSortsByAWhitelistedField() {
		String admin = tokenFor(newUser(Role.ADMIN, "Admin"));
		String marker = marker();
		User charlie = newUser(Role.CUSTOMER, marker + " charlie");
		User alpha = newUser(Role.CUSTOMER, marker + " alpha");
		User bravo = newUser(Role.CUSTOMER, marker + " bravo");

		assertThat(ids(list(admin, "q=" + marker + "&sort=fullName,asc"))).containsExactly(alpha.getId(),
				bravo.getId(), charlie.getId());
		assertThat(ids(list(admin, "q=" + marker + "&sort=fullName,desc"))).containsExactly(charlie.getId(),
				bravo.getId(), alpha.getId());
	}

	@Test
	void anUnknownSortFieldIsABadRequestNotAServerError() {
		String admin = tokenFor(newUser(Role.ADMIN, "Admin"));

		var result = list(admin, "sort=passwordHash,asc");

		assertProblem(result, HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
		assertThat(result).bodyJson().extractingPath("$.errors[0].field").isEqualTo("sort");
	}

	@Test
	void invalidPagingAndFilterValuesAreBadRequests() {
		String admin = tokenFor(newUser(Role.ADMIN, "Admin"));

		assertProblem(list(admin, "page=-1"), HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
		assertProblem(list(admin, "size=0"), HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
		assertProblem(list(admin, "sort=email,sideways"), HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
		assertProblem(list(admin, "role=ROOT"), HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
		assertProblem(list(admin, "page=abc"), HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
		assertProblem(list(admin, "q=" + "x".repeat(101)), HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
	}

	@Test
	void aPageSizeAboveTheLimitIsCapped() {
		String admin = tokenFor(newUser(Role.ADMIN, "Admin"));

		assertThat(body(list(admin, "size=500")).get("size").asInt()).isEqualTo(100);
	}

	// --- update ---

	@Test
	void patchChangesOnlyTheGivenFields() {
		String admin = tokenFor(newUser(Role.ADMIN, "Admin"));
		User agent = newUser(Role.AGENT, "Old Name");

		var result = patch(admin, agent.getId(), Map.of("fullName", "  New Name "));

		assertThat(result).hasStatusOk();
		JsonNode body = body(result);
		assertThat(body.get("fullName").asString()).isEqualTo("New Name");
		assertThat(body.get("role").asString()).isEqualTo("AGENT");
		assertThat(body.get("active").asBoolean()).isTrue();
	}

	@Test
	void patchRejectsABlankName() {
		String admin = tokenFor(newUser(Role.ADMIN, "Admin"));
		User agent = newUser(Role.AGENT, "Name");

		var result = patch(admin, agent.getId(), Map.of("fullName", "   "));

		assertProblem(result, HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
		assertThat(result).bodyJson().extractingPath("$.errors[0].field").isEqualTo("fullName");
	}

	@Test
	void deactivatingAUserEndsTheirSessionsAndBlocksLogin() {
		String admin = tokenFor(newUser(Role.ADMIN, "Admin"));
		User agent = newUserWithPassword(Role.AGENT);
		String refreshToken = cookieValue(login(agent.getEmail(), PASSWORD));

		var result = patch(admin, agent.getId(), Map.of("active", false));

		assertThat(result).hasStatusOk().bodyJson().extractingPath("$.active").isEqualTo(false);
		assertThat(revokeReasons(agent)).containsExactly("USER_DISABLED");
		assertProblem(refresh(refreshToken), HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
		assertProblem(login(agent.getEmail(), PASSWORD), HttpStatus.FORBIDDEN, "FORBIDDEN");
	}

	@Test
	void aReactivatedUserCanLogInAgain() {
		String admin = tokenFor(newUser(Role.ADMIN, "Admin"));
		User agent = newUserWithPassword(Role.AGENT);
		patch(admin, agent.getId(), Map.of("active", false));

		assertThat(patch(admin, agent.getId(), Map.of("active", true))).hasStatusOk();

		assertThat(login(agent.getEmail(), PASSWORD)).hasStatusOk();
	}

	@Test
	void aRoleChangeEndsTheSessionsAndTheNextLoginCarriesTheNewRole() {
		String admin = tokenFor(newUser(Role.ADMIN, "Admin"));
		User agent = newUserWithPassword(Role.AGENT);
		String refreshToken = cookieValue(login(agent.getEmail(), PASSWORD));

		assertThat(patch(admin, agent.getId(), Map.of("role", "CUSTOMER"))).hasStatusOk()
			.bodyJson()
			.extractingPath("$.role")
			.isEqualTo("CUSTOMER");

		assertThat(revokeReasons(agent)).containsExactly("ROLE_CHANGED");
		assertProblem(refresh(refreshToken), HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
		String accessToken = body(login(agent.getEmail(), PASSWORD)).get("accessToken").asString();
		assertThat(roleClaim(accessToken)).isEqualTo("CUSTOMER");
	}

	@Test
	void anAdminCannotDemoteOrDeactivateThemselves() {
		User self = newUser(Role.ADMIN, "Self");
		newUser(Role.ADMIN, "Another admin");
		String token = tokenFor(self);

		var demote = patch(token, self.getId(), Map.of("role", "AGENT"));
		var deactivate = patch(token, self.getId(), Map.of("active", false));

		assertProblem(demote, HttpStatus.CONFLICT, "CONFLICT");
		assertThat(demote).bodyJson().extractingPath("$.detail").isEqualTo(UserService.CANNOT_CHANGE_SELF);
		assertProblem(deactivate, HttpStatus.CONFLICT, "CONFLICT");
		User reloaded = users.findById(self.getId()).orElseThrow();
		assertThat(reloaded.getRole()).isEqualTo(Role.ADMIN);
		assertThat(reloaded.isActive()).isTrue();
	}

	@Test
	void anAdminCanDemoteAnotherAdmin() {
		String admin = tokenFor(newUser(Role.ADMIN, "Admin"));
		User other = newUser(Role.ADMIN, "Other admin");

		assertThat(patch(admin, other.getId(), Map.of("role", "AGENT"))).hasStatusOk();
		assertThat(users.findById(other.getId()).orElseThrow().getRole()).isEqualTo(Role.AGENT);
	}

	@Test
	void aDeactivatedAdminsStaleTokenCannotUndoTheDeactivationOrCreateAdmins() {
		User former = newUser(Role.ADMIN, "Former admin");
		String staleToken = tokenFor(former);
		String admin = tokenFor(newUser(Role.ADMIN, "Admin"));
		assertThat(patch(admin, former.getId(), Map.of("active", false))).hasStatusOk();

		var reactivate = patch(staleToken, former.getId(), Map.of("active", true));
		var create = post(staleToken, Map.of("email", uniqueEmail(), "fullName", "Backdoor", "role", "ADMIN",
				"password", PASSWORD));

		assertForbidden(reactivate);
		assertThat(reactivate).bodyJson().extractingPath("$.detail").isEqualTo(UserService.NO_LONGER_ADMIN);
		assertForbidden(create);
		assertForbidden(list(staleToken, "size=1"));
		assertThat(users.findById(former.getId()).orElseThrow().isActive()).isFalse();
	}

	@Test
	void aPatchWithNameRoleAndActiveTogetherStoresAllOfThem() {
		String admin = tokenFor(newUser(Role.ADMIN, "Admin"));
		User agent = newUserWithPassword(Role.AGENT);
		cookieValue(login(agent.getEmail(), PASSWORD));

		assertThat(patch(admin, agent.getId(), Map.of("fullName", "New Name", "role", "CUSTOMER", "active", false)))
			.hasStatusOk();

		User reloaded = users.findById(agent.getId()).orElseThrow();
		assertThat(reloaded.getFullName()).isEqualTo("New Name");
		assertThat(reloaded.getRole()).isEqualTo(Role.CUSTOMER);
		assertThat(reloaded.isActive()).isFalse();
		assertThat(revokeReasons(agent)).containsExactly("USER_DISABLED");
	}

	@Test
	void searchTreatsABackslashLiterally() {
		String admin = tokenFor(newUser(Role.ADMIN, "Admin"));
		String marker = marker();
		User withBackslash = newUser(Role.CUSTOMER, marker + " a\\b");

		assertThat(ids(list(admin, "q=" + marker + " a\\"))).containsExactly(withBackslash.getId());
		assertThat(ids(list(admin, "q=" + marker + "\\"))).isEmpty();
	}

	@Test
	void anUnknownRoleInTheBodyIsAFieldError() {
		String admin = tokenFor(newUser(Role.ADMIN, "Admin"));
		User target = newUser(Role.CUSTOMER, "Target");

		var result = patch(admin, target.getId(), Map.of("role", "BOSS"));

		assertProblem(result, HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
		assertThat(result).bodyJson().extractingPath("$.errors[0].field").isEqualTo("role");
		assertThat(result).bodyJson()
			.extractingPath("$.errors[0].message")
			.isEqualTo("Must be one of: CUSTOMER, AGENT, ADMIN.");
	}

	@Test
	void aHugePageNumberIsABadRequest() {
		String admin = tokenFor(newUser(Role.ADMIN, "Admin"));

		var result = list(admin, "page=30000000&size=100");

		assertProblem(result, HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
		assertThat(result).bodyJson().extractingPath("$.errors[0].field").isEqualTo("page");
	}

	// --- helpers ---

	/** @param query name=value pairs joined with an ampersand; values are sent as they are, not URL-decoded */
	private MvcTestResult list(String token, String query) {
		var request = mvc.get().uri("/api/v1/users").header(HttpHeaders.AUTHORIZATION, token);
		for (String pair : query.split("&")) {
			int eq = pair.indexOf('=');
			request = request.param(pair.substring(0, eq), pair.substring(eq + 1));
		}
		return request.exchange();
	}

	private MvcTestResult post(String token, Map<String, ?> body) {
		return mvc.post()
			.uri("/api/v1/users")
			.header(HttpHeaders.AUTHORIZATION, token)
			.contentType(MediaType.APPLICATION_JSON)
			.content(json.writeValueAsString(body))
			.exchange();
	}

	private MvcTestResult patch(String token, long id, Map<String, ?> body) {
		return mvc.patch()
			.uri("/api/v1/users/{id}", id)
			.header(HttpHeaders.AUTHORIZATION, token)
			.contentType(MediaType.APPLICATION_JSON)
			.content(json.writeValueAsString(body))
			.exchange();
	}

	private MvcTestResult login(String email, String password) {
		return mvc.post()
			.uri("/api/v1/auth/login")
			.contentType(MediaType.APPLICATION_JSON)
			.content(json.writeValueAsString(Map.of("email", email, "password", password)))
			.exchange();
	}

	private MvcTestResult refresh(String token) {
		return mvc.post()
			.uri("/api/v1/auth/refresh")
			.header("X-Requested-With", "helpdesk")
			.cookie(new Cookie(COOKIE, token))
			.exchange();
	}

	/** A user whose password is not needed: tests talk to the API with a token minted for them. */
	private User newUser(Role role, String fullName) {
		return users.save(new User(uniqueEmail(), "not-a-real-hash", fullName, role));
	}

	private User newUserWithPassword(Role role) {
		return users.save(new User(uniqueEmail(), passwordEncoder.encode(PASSWORD), "Ravi Kumar", role));
	}

	private String tokenFor(User user) {
		return "Bearer " + jwtService.issueAccessToken(user).value();
	}

	private JsonNode body(MvcTestResult result) {
		return json.readTree(result.getResponse().getContentAsByteArray());
	}

	private List<Long> ids(MvcTestResult result) {
		assertThat(result).hasStatusOk();
		return body(result).get("content").valueStream().map(user -> user.get("id").asLong()).toList();
	}

	/** The revoke reasons of all the user's refresh tokens, oldest first. */
	private List<String> revokeReasons(User user) {
		return jdbc.queryForList("select revoke_reason from refresh_tokens where user_id = ? order by id", String.class,
				user.getId());
	}

	private String roleClaim(String accessToken) {
		String payload = accessToken.split("\\.")[1];
		Map<?, ?> claims = json.readValue(Base64.getUrlDecoder().decode(payload), HashMap.class);
		return (String) claims.get("role");
	}

	private static String cookieValue(MvcTestResult result) {
		assertThat(result).hasStatusOk();
		String header = result.getResponse().getHeader(HttpHeaders.SET_COOKIE);
		assertThat(header).as("Set-Cookie header").isNotNull();
		return header.substring((COOKIE + "=").length(), header.indexOf(';'));
	}

	private static void assertForbidden(MvcTestResult result) {
		assertProblem(result, HttpStatus.FORBIDDEN, "FORBIDDEN");
	}

	private static void assertProblem(MvcTestResult result, HttpStatus status, String code) {
		assertThat(result).hasStatus(status).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(result).bodyJson().extractingPath("$.code").isEqualTo(code);
	}

	/** A unique word for names, so a search only finds this test's users. */
	private static String marker() {
		return "m" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
	}

	private static String uniqueEmail() {
		return "user-" + UUID.randomUUID() + "@example.com";
	}

}
