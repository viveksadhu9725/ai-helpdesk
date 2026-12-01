package io.github.viveksadhu9725.helpdesk.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;

import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import io.github.viveksadhu9725.helpdesk.MutableClock;
import io.github.viveksadhu9725.helpdesk.common.security.JwtConfig;
import io.github.viveksadhu9725.helpdesk.common.security.JwtProperties;
import io.github.viveksadhu9725.helpdesk.user.Role;
import io.github.viveksadhu9725.helpdesk.user.User;

class JwtServiceTest {

	private static final String SECRET = base64("helpdesk-test-only-signing-key-0123456789-never-use-outside-tests");

	private static final Instant NOW = Instant.parse("2026-03-01T10:00:00Z");

	private final MutableClock clock = new MutableClock(NOW);

	private final JwtProperties properties = new JwtProperties(SECRET, Duration.ofMinutes(15));

	private final JwtConfig jwtConfig = new JwtConfig();

	private final JwtService jwtService = new JwtService(jwtConfig.jwtEncoder(properties), properties, clock);

	private final JwtDecoder decoder = jwtConfig.jwtDecoder(properties, clock);

	@Test
	void issuedTokenDecodesWithAllClaims() {
		var token = jwtService.issueAccessToken(user(42L, "asha@example.com", Role.AGENT));

		var jwt = decoder.decode(token.value());

		assertThat(jwt.getSubject()).isEqualTo("42");
		assertThat(jwt.getClaimAsString("email")).isEqualTo("asha@example.com");
		assertThat(jwt.getClaimAsString("role")).isEqualTo("AGENT");
		assertThat(jwt.getClaimAsString("iss")).isEqualTo("helpdesk");
		assertThat(jwt.getIssuedAt()).isEqualTo(NOW);
		assertThat(jwt.getExpiresAt()).isEqualTo(NOW.plus(Duration.ofMinutes(15)));
		assertThat(jwt.getHeaders().get("alg")).hasToString("HS256");
		assertThat(token.expiresAt()).isEqualTo(NOW.plus(Duration.ofMinutes(15)));
		assertThat(token.expiresInSeconds()).isEqualTo(900);
	}

	@Test
	void tokenIsStillValidAtTheLastSecondOfItsLifetime() {
		var token = jwtService.issueAccessToken(user(1L, "a@example.com", Role.CUSTOMER));
		clock.advance(Duration.ofMinutes(15));

		assertThat(decoder.decode(token.value()).getSubject()).isEqualTo("1");
	}

	@Test
	void expiredTokenIsRejected() {
		var token = jwtService.issueAccessToken(user(1L, "a@example.com", Role.CUSTOMER));
		clock.advance(Duration.ofMinutes(15).plusSeconds(1));

		assertThatExceptionOfType(JwtException.class).isThrownBy(() -> decoder.decode(token.value()))
			.withMessageContaining("expired");
	}

	@Test
	void tokenWithTamperedPayloadIsRejected() {
		var token = jwtService.issueAccessToken(user(1L, "a@example.com", Role.CUSTOMER)).value();
		String[] parts = token.split("\\.");
		String forgedPayload = base64Url(new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8)
			.replace("CUSTOMER", "ADMIN"));
		String forged = parts[0] + "." + forgedPayload + "." + parts[2];

		assertThatExceptionOfType(BadJwtException.class).isThrownBy(() -> decoder.decode(forged));
	}

	@Test
	void tokenSignedWithAnotherSecretIsRejected() {
		var otherProperties = new JwtProperties(base64("another-secret-that-is-long-enough-for-hs256!!"),
				Duration.ofMinutes(15));
		var otherService = new JwtService(jwtConfig.jwtEncoder(otherProperties), otherProperties, clock);
		var token = otherService.issueAccessToken(user(1L, "a@example.com", Role.ADMIN));

		assertThatExceptionOfType(BadJwtException.class).isThrownBy(() -> decoder.decode(token.value()));
	}

	@Test
	void unsignedTokenWithAlgNoneIsRejected() {
		String header = base64Url("{\"alg\":\"none\"}");
		String payload = base64Url("{\"sub\":\"1\",\"role\":\"ADMIN\",\"iss\":\"helpdesk\",\"exp\":"
				+ NOW.plusSeconds(600).getEpochSecond() + "}");

		assertThatExceptionOfType(BadJwtException.class).isThrownBy(() -> decoder.decode(header + "." + payload + "."));
	}

	@Test
	void tokenSignedWithAnotherHmacAlgorithmIsRejected() {
		var hs512Encoder = NimbusJwtEncoder.withSecretKey(properties.signingKey()).algorithm(MacAlgorithm.HS512).build();
		String token = encode(hs512Encoder, MacAlgorithm.HS512, validClaims().build());

		assertThatExceptionOfType(BadJwtException.class).isThrownBy(() -> decoder.decode(token));
	}

	@Test
	void tokenFromAnotherIssuerIsRejected() {
		String token = encode(jwtConfig.jwtEncoder(properties), MacAlgorithm.HS256,
				validClaims().issuer("someone-else").build());

		assertThatExceptionOfType(JwtException.class).isThrownBy(() -> decoder.decode(token));
	}

	@Test
	void tokenWithoutExpiryIsRejected() {
		var claims = JwtClaimsSet.builder().issuer("helpdesk").subject("1").issuedAt(NOW).claim("role", "ADMIN").build();
		String token = encode(jwtConfig.jwtEncoder(properties), MacAlgorithm.HS256, claims);

		assertThatExceptionOfType(JwtException.class).isThrownBy(() -> decoder.decode(token));
	}

	private JwtClaimsSet.Builder validClaims() {
		return JwtClaimsSet.builder()
			.issuer("helpdesk")
			.subject("1")
			.issuedAt(NOW)
			.expiresAt(NOW.plusSeconds(600))
			.claim("role", "ADMIN");
	}

	private static String encode(org.springframework.security.oauth2.jwt.JwtEncoder encoder, MacAlgorithm algorithm,
			JwtClaimsSet claims) {
		return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(algorithm).build(), claims)).getTokenValue();
	}

	static User user(Long id, String email, Role role) {
		var user = new User(email, "$2a$12$hash", "Asha Rao", role);
		ReflectionTestUtils.setField(user, "id", id);
		return user;
	}

	private static String base64(String raw) {
		return Base64.getEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
	}

	private static String base64Url(String raw) {
		return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
	}

}
