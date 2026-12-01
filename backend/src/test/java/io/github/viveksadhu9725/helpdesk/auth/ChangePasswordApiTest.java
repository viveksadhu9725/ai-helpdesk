package io.github.viveksadhu9725.helpdesk.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import io.github.viveksadhu9725.helpdesk.IntegrationTest;
import io.github.viveksadhu9725.helpdesk.user.Role;
import io.github.viveksadhu9725.helpdesk.user.User;
import io.github.viveksadhu9725.helpdesk.user.UserRepository;
import jakarta.servlet.http.Cookie;
import tools.jackson.databind.json.JsonMapper;

/** Changing your own password through the real security filter chain and a real database. */
@IntegrationTest
class ChangePasswordApiTest {

	private static final String PASSWORD = "Secret-pass-2026";

	private static final String NEW_PASSWORD = "Fresh-pass-2027";

	private static final String COOKIE = "helpdesk_refresh";

	@Autowired
	private MockMvcTester mvc;

	@Autowired
	private UserRepository users;

	@Autowired
	private PasswordEncoder passwordEncoder;

	@Autowired
	private RefreshTokenService refreshTokens;

	@Autowired
	private JwtService jwtService;

	@Autowired
	private JsonMapper json;

	@Test
	void changingThePasswordKeepsThisSessionAndEndsTheOthers() {
		User user = newUser();
		var login = login(user.getEmail(), PASSWORD);
		String thisSession = cookieValue(login);
		String otherSession = refreshTokens.issue(user).value();

		var result = changePassword(accessToken(login), thisSession, PASSWORD, NEW_PASSWORD);

		assertThat(result).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(refresh(thisSession)).hasStatusOk();
		assertProblem(refresh(otherSession), HttpStatus.UNAUTHORIZED);
		assertProblem(login(user.getEmail(), PASSWORD), HttpStatus.UNAUTHORIZED);
		assertThat(login(user.getEmail(), NEW_PASSWORD)).hasStatusOk();
	}

	@Test
	void withoutARefreshCookieEverySessionEnds() {
		User user = newUser();
		var login = login(user.getEmail(), PASSWORD);
		String session = cookieValue(login);

		assertThat(changePassword(accessToken(login), null, PASSWORD, NEW_PASSWORD)).hasStatus(HttpStatus.NO_CONTENT);

		assertProblem(refresh(session), HttpStatus.UNAUTHORIZED);
	}

	@Test
	void aWrongCurrentPasswordIsUnauthorized() {
		User user = newUser();

		var result = changePassword(tokenFor(user), null, "Wrong-pass-1", NEW_PASSWORD);

		assertProblem(result, HttpStatus.UNAUTHORIZED);
		assertThat(result).bodyJson().extractingPath("$.detail").isEqualTo("Current password is incorrect");
		assertThat(login(user.getEmail(), PASSWORD)).hasStatusOk();
	}

	@Test
	void aWeakNewPasswordIsRejected() {
		User user = newUser();

		var result = changePassword(tokenFor(user), null, PASSWORD, "weakweak");

		assertProblem(result, HttpStatus.BAD_REQUEST);
		assertThat(result).bodyJson().extractingPath("$.errors[0].field").isEqualTo("newPassword");
		assertThat(result).bodyJson()
			.extractingPath("$.errors[0].message")
			.isEqualTo("Password must contain at least one digit.");
	}

	@Test
	void theNewPasswordMustDifferFromTheCurrentOne() {
		User user = newUser();

		var result = changePassword(tokenFor(user), null, PASSWORD, PASSWORD);

		assertProblem(result, HttpStatus.BAD_REQUEST);
		assertThat(result).bodyJson()
			.extractingPath("$.errors[0].message")
			.isEqualTo("New password must be different from the current password.");
	}

	@Test
	void missingFieldsAreRejected() {
		var result = mvc.post()
			.uri("/api/v1/auth/change-password")
			.header(HttpHeaders.AUTHORIZATION, tokenFor(newUser()))
			.contentType(MediaType.APPLICATION_JSON)
			.content("{}")
			.exchange();

		assertProblem(result, HttpStatus.BAD_REQUEST);
		assertThat(result).bodyJson()
			.extractingPath("$.errors[*].field")
			.asArray()
			.containsExactlyInAnyOrder("currentPassword", "newPassword");
	}

	@Test
	void aTokenIsRequired() {
		var result = mvc.post()
			.uri("/api/v1/auth/change-password")
			.contentType(MediaType.APPLICATION_JSON)
			.content(json.writeValueAsString(Map.of("currentPassword", PASSWORD, "newPassword", NEW_PASSWORD)))
			.exchange();

		assertProblem(result, HttpStatus.UNAUTHORIZED);
	}

	private MvcTestResult changePassword(String bearer, String refreshCookie, String current, String next) {
		var request = mvc.post()
			.uri("/api/v1/auth/change-password")
			.header(HttpHeaders.AUTHORIZATION, bearer)
			.contentType(MediaType.APPLICATION_JSON)
			.content(json.writeValueAsString(Map.of("currentPassword", current, "newPassword", next)));
		if (refreshCookie != null) {
			request = request.cookie(new Cookie(COOKIE, refreshCookie));
		}
		return request.exchange();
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

	private User newUser() {
		return users.save(new User("user-" + UUID.randomUUID() + "@example.com", passwordEncoder.encode(PASSWORD),
				"Asha Rao", Role.CUSTOMER));
	}

	private String tokenFor(User user) {
		return "Bearer " + jwtService.issueAccessToken(user).value();
	}

	private String accessToken(MvcTestResult login) {
		assertThat(login).hasStatusOk();
		return "Bearer " + json.readTree(login.getResponse().getContentAsByteArray()).get("accessToken").asString();
	}

	private static String cookieValue(MvcTestResult result) {
		String header = result.getResponse().getHeader(HttpHeaders.SET_COOKIE);
		assertThat(header).as("Set-Cookie header").isNotNull();
		return header.substring((COOKIE + "=").length(), header.indexOf(';'));
	}

	private static void assertProblem(MvcTestResult result, HttpStatus status) {
		assertThat(result).hasStatus(status).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(result).bodyJson().extractingPath("$.code").isEqualTo(status == HttpStatus.BAD_REQUEST
				? "VALIDATION_FAILED" : status.name());
	}

}
