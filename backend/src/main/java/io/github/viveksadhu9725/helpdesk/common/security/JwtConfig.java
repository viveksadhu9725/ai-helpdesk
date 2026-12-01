package io.github.viveksadhu9725.helpdesk.common.security;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

/**
 * Signs and checks access tokens with one shared secret (HMAC-SHA256). The backend is both the
 * issuer and the only reader of these tokens, so a symmetric key is enough; no key pair or key
 * server is needed.
 */
@Configuration(proxyBeanMethods = false)
public class JwtConfig {

	/** The {@code iss} claim of every token. Tokens with another issuer are rejected. */
	public static final String ISSUER = "helpdesk";

	public static final String EMAIL_CLAIM = "email";

	public static final String ROLE_CLAIM = "role";

	@Bean
	public JwtEncoder jwtEncoder(JwtProperties properties) {
		return NimbusJwtEncoder.withSecretKey(properties.signingKey()).algorithm(MacAlgorithm.HS256).build();
	}

	/**
	 * Accepts only tokens that are signed with HS256 and our key ({@code alg=none}, other
	 * algorithms and other keys fail), come from our issuer, have a subject and an expiry, and
	 * have not expired according to the application clock.
	 *
	 * <p>No clock skew is allowed: the same server issues and checks the tokens, so a token lives
	 * exactly as long as the configured lifetime.
	 */
	@Bean
	public JwtDecoder jwtDecoder(JwtProperties properties, Clock clock) {
		NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(properties.signingKey())
			.macAlgorithm(MacAlgorithm.HS256)
			.build();
		JwtTimestampValidator timestamps = new JwtTimestampValidator(Duration.ZERO);
		timestamps.setClock(clock);
		OAuth2TokenValidator<Jwt> validator = new DelegatingOAuth2TokenValidator<>(timestamps,
				new JwtIssuerValidator(ISSUER),
				// The timestamp validator skips a token without "exp", which would never expire.
				new JwtClaimValidator<Instant>(JwtClaimNames.EXP, Objects::nonNull),
				new JwtClaimValidator<String>(JwtClaimNames.SUB, Objects::nonNull));
		decoder.setJwtValidator(validator);
		return decoder;
	}

}
