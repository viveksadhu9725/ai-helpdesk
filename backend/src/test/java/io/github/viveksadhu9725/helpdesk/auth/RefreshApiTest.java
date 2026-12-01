package io.github.viveksadhu9725.helpdesk.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MockMvcTester.MockMvcRequestBuilder;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import io.github.viveksadhu9725.helpdesk.IntegrationTest;
import io.github.viveksadhu9725.helpdesk.user.UserRepository;
import jakarta.servlet.http.Cookie;
import tools.jackson.databind.json.JsonMapper;

/**
 * Refresh and logout through the real security filter chain and a real database. The tests run
 * on the system clock, so "after the grace window" is simulated by moving the rotation time of a
 * token back in the database instead of waiting.
 */
@IntegrationTest
class RefreshApiTest {

	private static final String PASSWORD = "Secret-pass-2026";

	private static final String COOKIE = "helpdesk_refresh";

	private static final String SESSION_EXPIRED = "Session expired, please sign in again";

	@Autowired
	private MockMvcTester mvc;

	@Autowired
	private UserRepository users;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JwtEncoder jwtEncoder;

	@Autowired
	private JsonMapper json;

	@Test
	void loginSetsALockedDownRefreshCookie() {
		String email = registerUser();

		var result = login(email);

		assertThat(result).hasStatusOk();
		String header = setCookie(result);
		assertThat(header).startsWith(COOKIE + "=")
			.contains("; Path=/api/v1/auth", "; HttpOnly", "; SameSite=Strict")
			.doesNotContain("; Secure");
		// Seven days, minus the moment that passed between issuing the token and building the cookie.
		long maxAge = Long.parseLong(header.replaceAll(".*; Max-Age=(\\d+);.*", "$1"));
		assertThat(maxAge).isBetween(Duration.ofDays(7).toSeconds() - 5, Duration.ofDays(7).toSeconds());
		assertThat(result).bodyJson().extractingPath("$.accessToken").asString().isNotBlank();
	}

	@Test
	void registerSetsTheRefreshCookie() {
		var result = register(uniqueEmail());

		assertThat(result).hasStatus(HttpStatus.CREATED);
		assertThat(setCookie(result)).startsWith(COOKIE + "=").contains("; HttpOnly", "; SameSite=Strict");
		assertThat(cookieValue(result)).hasSize(43);
	}

	@Test
	void onlyTheHashOfTheTokenIsStored() {
		String token = cookieValue(login(registerUser()));

		assertThat(jdbc.queryForObject("select count(*) from refresh_tokens where token_hash = ?", Integer.class,
				token)).isZero();
		assertThat(jdbc.queryForObject("select count(*) from refresh_tokens where token_hash = ?", Integer.class,
				RefreshTokenService.hash(token))).isOne();
	}

	@Test
	void refreshReturnsANewAccessTokenAndRotatesTheCookie() {
		String email = registerUser();
		String first = cookieValue(login(email));

		var result = refresh(first);

		assertThat(result).hasStatusOk();
		assertThat(result).bodyJson().extractingPath("$.tokenType").isEqualTo("Bearer");
		assertThat(result).bodyJson().extractingPath("$.user.email").isEqualTo(email);
		String second = cookieValue(result);
		assertThat(second).hasSize(43).isNotEqualTo(first);
		assertThat(setCookie(result)).contains("; HttpOnly", "; SameSite=Strict", "; Path=/api/v1/auth");
		String accessToken = json.readTree(result.getResponse().getContentAsByteArray()).get("accessToken").asString();
		assertThat(mvc.get().uri("/api/v1/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
			.hasStatusOk();
		assertThat(refresh(second)).hasStatusOk();
	}

	@Test
	void reusingARotatedTokenAfterTheGraceWindowEndsTheWholeSession() {
		String first = cookieValue(login(registerUser()));
		String second = cookieValue(refresh(first));
		moveRotationBack(first, Duration.ofSeconds(11));

		var reuse = refresh(first);

		assertSessionExpired(reuse);
		assertSessionExpired(refresh(second));
		assertThat(revokeReason(second)).isEqualTo("REUSE_DETECTED");
	}

	@Test
	void reusingARotatedTokenInsideTheGraceWindowKeepsTheSession() {
		String first = cookieValue(login(registerUser()));
		String second = cookieValue(refresh(first));

		assertSessionExpired(refresh(first));

		assertThat(refresh(second)).hasStatusOk();
	}

	@Test
	void refreshWithoutTheCustomHeaderIsForbidden() {
		String token = cookieValue(login(registerUser()));

		var missing = mvc.post().uri("/api/v1/auth/refresh").cookie(new Cookie(COOKIE, token)).exchange();
		var wrong = mvc.post()
			.uri("/api/v1/auth/refresh")
			.header("X-Requested-With", "XMLHttpRequest")
			.cookie(new Cookie(COOKIE, token))
			.exchange();

		assertProblem(missing, HttpStatus.FORBIDDEN, "FORBIDDEN");
		assertProblem(wrong, HttpStatus.FORBIDDEN, "FORBIDDEN");
		// The token was not used up by the refused requests.
		assertThat(refresh(token)).hasStatusOk();
	}

	@Test
	void refreshWithoutACookieIsUnauthorized() {
		var result = mvc.post().uri("/api/v1/auth/refresh").header("X-Requested-With", "helpdesk").exchange();

		assertSessionExpired(result);
	}

	@Test
	void refreshWithAnUnknownTokenIsUnauthorized() {
		assertSessionExpired(refresh("not-a-real-token"));
	}

	@Test
	void refreshForADisabledUserIsUnauthorizedAndRevokesTheSession() {
		String email = registerUser();
		String token = cookieValue(login(email));
		var user = users.findByEmail(email).orElseThrow();
		user.deactivate();
		users.save(user);

		assertSessionExpired(refresh(token));
		assertThat(revokeReason(token)).isEqualTo("USER_DISABLED");
	}

	@Test
	void logoutEndsTheSessionAndClearsTheCookie() {
		String token = cookieValue(login(registerUser()));

		var result = logout(mvc.post().uri("/api/v1/auth/logout").cookie(new Cookie(COOKIE, token)));

		assertThat(result).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(setCookie(result)).startsWith(COOKIE + "=;")
			.contains("; Max-Age=0", "; Path=/api/v1/auth", "; HttpOnly", "; SameSite=Strict");
		assertThat(revokeReason(token)).isEqualTo("LOGOUT");
		assertSessionExpired(refresh(token));
	}

	@Test
	void logoutEndsEveryTokenOfTheSession() {
		String first = cookieValue(login(registerUser()));
		String second = cookieValue(refresh(first));

		logout(mvc.post().uri("/api/v1/auth/logout").cookie(new Cookie(COOKIE, first)));

		assertSessionExpired(refresh(second));
	}

	@Test
	void logoutWithATokenRotatedLongAgoIsRecordedAsReuse() {
		String first = cookieValue(login(registerUser()));
		String second = cookieValue(refresh(first));
		moveRotationBack(first, Duration.ofSeconds(11));

		var result = logout(mvc.post().uri("/api/v1/auth/logout").cookie(new Cookie(COOKIE, first)));

		assertThat(result).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(revokeReason(second)).isEqualTo("REUSE_DETECTED");
	}

	@Test
	void crossSiteScriptsMayNotSendTheCustomHeader() {
		// The custom header is a CSRF defence only while no other origin may send it.
		var preflight = mvc.options()
			.uri("/api/v1/auth/refresh")
			.header(HttpHeaders.ORIGIN, "https://evil.example")
			.header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
			.header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "X-Requested-With")
			.exchange();

		assertThat(preflight).doesNotContainHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN);
	}

	@Test
	void logoutWithoutACookieStillSucceedsAndClearsIt() {
		var result = logout(mvc.post().uri("/api/v1/auth/logout"));

		assertThat(result).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(setCookie(result)).contains("; Max-Age=0");
	}

	@Test
	void logoutWithAnUnknownCookieStillSucceeds() {
		var result = logout(mvc.post().uri("/api/v1/auth/logout").cookie(new Cookie(COOKIE, "not-a-real-token")));

		assertThat(result).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(setCookie(result)).contains("; Max-Age=0");
	}

	@Test
	void logoutWithoutTheCustomHeaderIsForbidden() {
		String token = cookieValue(login(registerUser()));

		var result = mvc.post().uri("/api/v1/auth/logout").cookie(new Cookie(COOKIE, token)).exchange();

		assertProblem(result, HttpStatus.FORBIDDEN, "FORBIDDEN");
		assertThat(revokeReason(token)).isNull();
	}

	@Test
	void logoutWorksWithAnExpiredAccessToken() {
		String token = cookieValue(login(registerUser()));

		var result = logout(mvc.post()
			.uri("/api/v1/auth/logout")
			.header(HttpHeaders.AUTHORIZATION, "Bearer " + expiredAccessToken())
			.cookie(new Cookie(COOKIE, token)));

		assertThat(result).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(revokeReason(token)).isEqualTo("LOGOUT");
	}

	@Test
	void aStaleAuthorizationHeaderDoesNotBlockRefresh() {
		String token = cookieValue(login(registerUser()));

		var result = mvc.post()
			.uri("/api/v1/auth/refresh")
			.header("X-Requested-With", "helpdesk")
			.header(HttpHeaders.AUTHORIZATION, "Bearer not-a-jwt")
			.cookie(new Cookie(COOKIE, token))
			.exchange();

		assertThat(result).hasStatusOk();
	}

	private MvcTestResult refresh(String token) {
		return mvc.post()
			.uri("/api/v1/auth/refresh")
			.header("X-Requested-With", "helpdesk")
			.cookie(new Cookie(COOKIE, token))
			.exchange();
	}

	private MvcTestResult logout(MockMvcRequestBuilder request) {
		return request.header("X-Requested-With", "helpdesk").exchange();
	}

	private String registerUser() {
		String email = uniqueEmail();
		assertThat(register(email)).hasStatus(HttpStatus.CREATED);
		return email;
	}

	private MvcTestResult register(String email) {
		return mvc.post()
			.uri("/api/v1/auth/register")
			.contentType(MediaType.APPLICATION_JSON)
			.content(json.writeValueAsString(Map.of("email", email, "password", PASSWORD, "fullName", "Asha Rao")))
			.exchange();
	}

	private MvcTestResult login(String email) {
		return mvc.post()
			.uri("/api/v1/auth/login")
			.contentType(MediaType.APPLICATION_JSON)
			.content(json.writeValueAsString(Map.of("email", email, "password", PASSWORD)))
			.exchange();
	}

	/** Pretends the token was rotated longer ago than it really was. */
	private void moveRotationBack(String token, Duration by) {
		int updated = jdbc.update("update refresh_tokens set revoked_at = revoked_at - make_interval(secs => ?) "
				+ "where token_hash = ? and revoke_reason = 'ROTATED'", by.toSeconds(), RefreshTokenService.hash(token));
		assertThat(updated).isOne();
	}

	private String revokeReason(String token) {
		return jdbc.queryForObject("select revoke_reason from refresh_tokens where token_hash = ?", String.class,
				RefreshTokenService.hash(token));
	}

	private String expiredAccessToken() {
		Instant past = Instant.now().minus(Duration.ofHours(1));
		JwtClaimsSet claims = JwtClaimsSet.builder()
			.issuer("helpdesk")
			.subject("1")
			.issuedAt(past)
			.expiresAt(past.plus(Duration.ofMinutes(15)))
			.claim("role", "CUSTOMER")
			.build();
		return jwtEncoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
			.getTokenValue();
	}

	private static String setCookie(MvcTestResult result) {
		String header = result.getResponse().getHeader(HttpHeaders.SET_COOKIE);
		assertThat(header).as("Set-Cookie header").isNotNull();
		return header;
	}

	private static String cookieValue(MvcTestResult result) {
		String header = setCookie(result);
		return header.substring((COOKIE + "=").length(), header.indexOf(';'));
	}

	private static void assertSessionExpired(MvcTestResult result) {
		assertProblem(result, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
		assertThat(result).bodyJson().extractingPath("$.detail").isEqualTo(SESSION_EXPIRED);
	}

	private static void assertProblem(MvcTestResult result, HttpStatus status, String code) {
		assertThat(result).hasStatus(status).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(result).bodyJson().extractingPath("$.code").isEqualTo(code);
	}

	private static String uniqueEmail() {
		return "user-" + UUID.randomUUID() + "@example.com";
	}

}
