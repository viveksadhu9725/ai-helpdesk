package io.github.viveksadhu9725.helpdesk.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import io.github.viveksadhu9725.helpdesk.IntegrationTest;
import io.github.viveksadhu9725.helpdesk.common.security.JwtProperties;
import io.github.viveksadhu9725.helpdesk.user.UserRepository;
import tools.jackson.databind.json.JsonMapper;

/**
 * The auth endpoints through the real security filter chain and a real database. Every test uses
 * its own email, so tests don't share accounts or rate-limit counters.
 */
@IntegrationTest
class AuthApiTest {

	private static final String PASSWORD = "Secret-pass-2026";

	@Autowired
	private MockMvcTester mvc;

	@Autowired
	private UserRepository users;

	@Autowired
	private JwtEncoder jwtEncoder;

	@Autowired
	private JsonMapper json;

	@Test
	void registerLoginAndMeWorkEndToEnd() {
		String email = uniqueEmail();

		var registered = register(email, PASSWORD, "Asha Rao");
		assertThat(registered).hasStatus(HttpStatus.CREATED);
		assertThat(registered).bodyJson().extractingPath("$.user.role").isEqualTo("CUSTOMER");

		var login = login(email.toUpperCase(), PASSWORD);
		assertThat(login).hasStatusOk();
		String token = json.readTree(login.getResponse().getContentAsByteArray()).get("accessToken").asString();

		var me = mvc.get().uri("/api/v1/auth/me").header(HttpHeaders.AUTHORIZATION, bearer(token));
		assertThat(me).hasStatusOk().bodyJson().extractingPath("$.email").isEqualTo(email);
		assertThat(users.findByEmail(email).orElseThrow().getLastLoginAt()).isNotNull();
	}

	@Test
	void loginReturnsTheTimeOfThisLoginNotThePreviousOne() {
		String email = uniqueEmail();
		register(email, PASSWORD, "Asha Rao");

		var first = login(email, PASSWORD);
		var second = login(email, PASSWORD);

		Instant stored = users.findByEmail(email).orElseThrow().getLastLoginAt();
		assertThat(Instant.parse(json.readTree(second.getResponse().getContentAsByteArray())
			.get("user")
			.get("lastLoginAt")
			.asString())).isEqualTo(stored);
		assertThat(json.readTree(first.getResponse().getContentAsByteArray()).get("user").get("lastLoginAt").isNull())
			.isFalse();
	}

	@Test
	void registerReturnsATokenAndTheNewUser() {
		String email = uniqueEmail();

		var result = register(" " + email.toUpperCase() + " ", PASSWORD, "  Asha Rao  ");

		assertThat(result).hasStatus(HttpStatus.CREATED).hasContentType(MediaType.APPLICATION_JSON);
		assertThat(result).bodyJson().extractingPath("$.tokenType").isEqualTo("Bearer");
		assertThat(result).bodyJson().extractingPath("$.expiresIn").isEqualTo(900);
		assertThat(result).bodyJson().extractingPath("$.accessToken").asString().isNotBlank();
		assertThat(result).bodyJson().extractingPath("$.user.email").isEqualTo(email);
		assertThat(result).bodyJson().extractingPath("$.user.fullName").isEqualTo("Asha Rao");
		assertThat(result).bodyJson().extractingPath("$.user.id").isNotNull();
		assertThat(result).bodyText().doesNotContain("password");
	}

	@Test
	void registeringAnExistingEmailIsAConflict() {
		String email = uniqueEmail();
		register(email, PASSWORD, "Asha Rao");

		var result = register(email.toUpperCase(), PASSWORD, "Someone Else");

		assertProblem(result, HttpStatus.CONFLICT, "CONFLICT");
	}

	@Test
	void invalidRegisterBodyListsEveryFieldError() {
		var result = mvc.post().uri("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON).content("""
				{"email": "not-an-email", "fullName": "   "}
				""").exchange();

		assertProblem(result, HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
		assertThat(result).bodyJson()
			.extractingPath("$.errors[*].field")
			.asArray()
			.containsExactlyInAnyOrder("email", "password", "fullName");
	}

	@Test
	void weakPasswordIsAValidationErrorOnThePasswordField() {
		var result = register(uniqueEmail(), "password", "Asha Rao");

		assertProblem(result, HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
		assertThat(result).bodyJson().extractingPath("$.errors[*].field").asArray().containsOnly("password");
		assertThat(result).bodyJson()
			.extractingPath("$.errors[0].message")
			.isEqualTo("Password must contain at least one digit.");
	}

	@Test
	void wrongPasswordAndUnknownEmailGetTheSameAnswer() {
		String email = uniqueEmail();
		register(email, PASSWORD, "Asha Rao");

		var wrongPassword = login(email, "Wrong-pass-2026");
		var unknownEmail = login(uniqueEmail(), PASSWORD);

		assertProblem(wrongPassword, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
		assertProblem(unknownEmail, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
		assertThat(wrongPassword).bodyJson().extractingPath("$.detail").isEqualTo("Invalid email or password");
		assertThat(unknownEmail).bodyJson().extractingPath("$.detail").isEqualTo("Invalid email or password");
	}

	@Test
	void disabledAccountCannotLogIn() {
		String email = uniqueEmail();
		register(email, PASSWORD, "Asha Rao");
		var user = users.findByEmail(email).orElseThrow();
		user.deactivate();
		users.save(user);

		var result = login(email, PASSWORD);

		assertProblem(result, HttpStatus.FORBIDDEN, "FORBIDDEN");
		assertThat(result).bodyJson().extractingPath("$.detail").isEqualTo("This account is disabled");
	}

	@Test
	void sixthFailedLoginWithinAMinuteIsRateLimited() {
		String email = uniqueEmail();
		for (int i = 0; i < 5; i++) {
			assertThat(login(email, "Wrong-pass-2026")).hasStatus(HttpStatus.UNAUTHORIZED);
		}

		var result = login(email, "Wrong-pass-2026");

		assertProblem(result, HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED");
		assertThat(result).headers().containsHeader(HttpHeaders.RETRY_AFTER);
		assertThat(Long.parseLong(result.getResponse().getHeader(HttpHeaders.RETRY_AFTER))).isBetween(1L, 60L);
	}

	@Test
	void registerIgnoresARoleSentByTheClient() {
		String email = uniqueEmail();

		var result = mvc.post()
			.uri("/api/v1/auth/register")
			.contentType(MediaType.APPLICATION_JSON)
			.content(json.writeValueAsString(
					Map.of("email", email, "password", PASSWORD, "fullName", "Asha Rao", "role", "ADMIN")))
			.exchange();

		assertThat(result).hasStatus(HttpStatus.CREATED);
		assertThat(result).bodyJson().extractingPath("$.user.role").isEqualTo("CUSTOMER");
		assertThat(users.findByEmail(email).orElseThrow().getRole()).hasToString("CUSTOMER");
	}

	@Test
	void blankLoginFieldsAreValidationErrors() {
		var result = mvc.post().uri("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON).content("""
				{"email": " "}
				""").exchange();

		assertProblem(result, HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
		assertThat(result).bodyJson()
			.extractingPath("$.errors[*].field")
			.asArray()
			.containsExactlyInAnyOrder("email", "password");
	}

	@Test
	void loginAndRegisterIgnoreAStaleAuthorizationHeader() {
		// A client may still send its expired token; that must not block getting a new one.
		Instant past = Instant.now().minus(Duration.ofHours(1));
		String expired = bearer(sign(jwtEncoder, MacAlgorithm.HS256, claims(past, past.plus(Duration.ofMinutes(15)))));
		String email = uniqueEmail();

		var registered = mvc.post()
			.uri("/api/v1/auth/register")
			.header(HttpHeaders.AUTHORIZATION, expired)
			.contentType(MediaType.APPLICATION_JSON)
			.content(json.writeValueAsString(Map.of("email", email, "password", PASSWORD, "fullName", "Asha Rao")))
			.exchange();
		var loggedIn = mvc.post()
			.uri("/api/v1/auth/login")
			.header(HttpHeaders.AUTHORIZATION, "Bearer not-a-jwt")
			.contentType(MediaType.APPLICATION_JSON)
			.content(json.writeValueAsString(Map.of("email", email, "password", PASSWORD)))
			.exchange();

		assertThat(registered).hasStatus(HttpStatus.CREATED);
		assertThat(loggedIn).hasStatusOk();
	}

	@Test
	void meWithoutATokenIsUnauthorized() {
		var result = mvc.get().uri("/api/v1/auth/me").exchange();

		assertProblem(result, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
		assertThat(result).headers().hasValue(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
	}

	@Test
	void meWithAnExpiredTokenIsUnauthorized() {
		Instant past = Instant.now().minus(Duration.ofHours(1));
		String token = sign(jwtEncoder, MacAlgorithm.HS256, claims(past, past.plus(Duration.ofMinutes(15))));

		assertInvalidToken(bearer(token));
	}

	@Test
	void meWithAGarbageTokenIsUnauthorized() {
		assertInvalidToken(bearer("not-a-jwt"));
	}

	@Test
	void meWithATokenSignedByAnotherKeyIsUnauthorized() {
		var otherKey = new JwtProperties(base64("another-secret-that-is-long-enough-for-hs256!!"), Duration.ofMinutes(15));
		var otherEncoder = NimbusJwtEncoder.withSecretKey(otherKey.signingKey()).build();

		assertInvalidToken(bearer(sign(otherEncoder, MacAlgorithm.HS256, validClaims())));
	}

	@Test
	void meWithAnUnsignedTokenIsUnauthorized() {
		String header = base64Url("{\"alg\":\"none\"}");
		String payload = base64Url("{\"sub\":\"1\",\"role\":\"ADMIN\",\"iss\":\"helpdesk\",\"exp\":"
				+ Instant.now().plusSeconds(600).getEpochSecond() + "}");

		assertInvalidToken(bearer(header + "." + payload + "."));
	}

	@Test
	void meForAUserThatNoLongerExistsIsUnauthorized() {
		var claims = JwtClaimsSet.builder()
			.issuer("helpdesk")
			.subject("999999999")
			.issuedAt(Instant.now())
			.expiresAt(Instant.now().plusSeconds(600))
			.claim("role", "CUSTOMER")
			.build();

		var result = mvc.get()
			.uri("/api/v1/auth/me")
			.header(HttpHeaders.AUTHORIZATION, bearer(sign(jwtEncoder, MacAlgorithm.HS256, claims)))
			.exchange();

		assertProblem(result, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
	}

	@Test
	void unknownPathsRequireAuthenticationToo() {
		assertProblem(mvc.get().uri("/api/v1/does-not-exist").exchange(), HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
	}

	@Test
	void publicEndpointsNeedNoToken() {
		assertThat(mvc.get().uri("/actuator/health")).hasStatusOk();
		assertThat(mvc.get().uri("/actuator/info")).hasStatusOk();
		assertThat(mvc.get().uri("/v3/api-docs")).hasStatusOk();
		assertThat(mvc.get().uri("/swagger-ui/index.html")).hasStatusOk();
		assertThat(mvc.get().uri("/swagger-ui.html")).hasStatus3xxRedirection();
	}

	@Test
	void responsesKeepSpringSecurityDefaultHeaders() {
		var result = login(uniqueEmail(), PASSWORD);

		assertThat(result).headers()
			.hasValue("X-Content-Type-Options", "nosniff")
			.hasValue("X-Frame-Options", "DENY")
			.containsHeader(HttpHeaders.CACHE_CONTROL);
		assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).contains("no-store");
	}

	private MvcTestResult register(String email, String password, String fullName) {
		return mvc.post()
			.uri("/api/v1/auth/register")
			.contentType(MediaType.APPLICATION_JSON)
			.content(json.writeValueAsString(Map.of("email", email, "password", password, "fullName", fullName)))
			.exchange();
	}

	private MvcTestResult login(String email, String password) {
		return mvc.post()
			.uri("/api/v1/auth/login")
			.contentType(MediaType.APPLICATION_JSON)
			.content(json.writeValueAsString(Map.of("email", email, "password", password)))
			.exchange();
	}

	private void assertInvalidToken(String authorization) {
		var result = mvc.get().uri("/api/v1/auth/me").header(HttpHeaders.AUTHORIZATION, authorization).exchange();

		assertProblem(result, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
		assertThat(result).bodyJson()
			.extractingPath("$.detail")
			.isEqualTo("The access token is invalid or has expired.");
		assertThat(result).headers().hasValue(HttpHeaders.WWW_AUTHENTICATE, "Bearer error=\"invalid_token\"");
	}

	private static void assertProblem(MvcTestResult result, HttpStatus status, String code) {
		assertThat(result).hasStatus(status).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(result).bodyJson().extractingPath("$.code").isEqualTo(code);
		assertThat(result).bodyJson().extractingPath("$.status").isEqualTo(status.value());
	}

	private static JwtClaimsSet validClaims() {
		return claims(Instant.now(), Instant.now().plusSeconds(600));
	}

	private static JwtClaimsSet claims(Instant issuedAt, Instant expiresAt) {
		return JwtClaimsSet.builder()
			.issuer("helpdesk")
			.subject("1")
			.issuedAt(issuedAt)
			.expiresAt(expiresAt)
			.claim("role", "ADMIN")
			.build();
	}

	private static String sign(JwtEncoder encoder, MacAlgorithm algorithm, JwtClaimsSet claims) {
		return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(algorithm).build(), claims)).getTokenValue();
	}

	private static String bearer(String token) {
		return "Bearer " + token;
	}

	private static String uniqueEmail() {
		return "user-" + UUID.randomUUID() + "@example.com";
	}

	private static String base64(String raw) {
		return Base64.getEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
	}

	private static String base64Url(String raw) {
		return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
	}

}
