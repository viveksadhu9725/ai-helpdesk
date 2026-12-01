package io.github.viveksadhu9725.helpdesk.auth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;

import io.github.viveksadhu9725.helpdesk.common.security.JwtConfig;
import io.github.viveksadhu9725.helpdesk.common.security.JwtProperties;
import io.github.viveksadhu9725.helpdesk.user.User;

/**
 * Issues access tokens. Checking incoming tokens is done by Spring Security's bearer-token
 * filter with the decoder from {@link JwtConfig}.
 */
@Service
public class JwtService {

	private final JwtEncoder encoder;

	private final Duration accessTtl;

	private final Clock clock;

	public JwtService(JwtEncoder encoder, JwtProperties properties, Clock clock) {
		this.encoder = encoder;
		this.accessTtl = properties.accessTtl();
		this.clock = clock;
	}

	/**
	 * Creates a signed token for the user: {@code sub} is the user id, plus {@code email} and
	 * {@code role}. The role in the token is what the user had at issue time; a change takes
	 * effect with the next token, at most one lifetime later.
	 */
	public AccessToken issueAccessToken(User user) {
		Instant issuedAt = clock.instant();
		Instant expiresAt = issuedAt.plus(accessTtl);
		JwtClaimsSet claims = JwtClaimsSet.builder()
			.issuer(JwtConfig.ISSUER)
			.subject(String.valueOf(user.getId()))
			.issuedAt(issuedAt)
			.expiresAt(expiresAt)
			.claim(JwtConfig.EMAIL_CLAIM, user.getEmail())
			.claim(JwtConfig.ROLE_CLAIM, user.getRole().name())
			.build();
		JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).type("JWT").build();
		String value = encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
		return new AccessToken(value, expiresAt, accessTtl.toSeconds());
	}

	/**
	 * A signed access token.
	 *
	 * @param value the compact JWT to send as {@code Authorization: Bearer <value>}
	 * @param expiresAt when it stops being accepted
	 * @param expiresInSeconds its lifetime, as returned to the client
	 */
	public record AccessToken(String value, Instant expiresAt, long expiresInSeconds) {

		/** The token is a credential, so it never appears in logs. */
		@Override
		public String toString() {
			return "AccessToken[expiresAt=" + expiresAt + "]";
		}

	}

}
