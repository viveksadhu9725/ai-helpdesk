package io.github.viveksadhu9725.helpdesk.common.security;

import java.time.Duration;
import java.util.Base64;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings for the access tokens, bound from {@code helpdesk.jwt.*} ({@code JWT_SECRET},
 * {@code JWT_ACCESS_TTL}).
 *
 * <p>The checks run when the properties are bound, so a missing or weak secret stops the
 * application at startup in every profile, instead of failing at the first login. Error messages
 * never contain the secret itself.
 *
 * @param secret base64-encoded HMAC key, at least 256 bits once decoded
 * @param accessTtl how long an access token is valid
 */
@ConfigurationProperties("helpdesk.jwt")
public record JwtProperties(String secret, Duration accessTtl) {

	/** HS256 needs a key at least as long as its 256-bit output (RFC 7518, section 3.2). */
	static final int MIN_SECRET_BYTES = 32;

	private static final String HOW_TO_GENERATE = " Generate one with: openssl rand -base64 64 "
			+ "(PowerShell: $b = New-Object byte[] 64; [Security.Cryptography.RandomNumberGenerator]::Create()"
			+ ".GetBytes($b); [Convert]::ToBase64String($b))";

	public JwtProperties {
		decode(secret);
		if (accessTtl == null || accessTtl.isNegative() || accessTtl.isZero()) {
			throw new IllegalArgumentException("JWT_ACCESS_TTL must be a positive duration, for example 15m.");
		}
	}

	/** The key that signs and verifies tokens with HMAC-SHA256. */
	public SecretKey signingKey() {
		return new SecretKeySpec(decode(secret), "HmacSHA256");
	}

	private static byte[] decode(String secret) {
		if (secret == null || secret.isBlank()) {
			throw new IllegalArgumentException("JWT_SECRET is not set." + HOW_TO_GENERATE);
		}
		byte[] key;
		try {
			key = Base64.getDecoder().decode(secret.strip());
		}
		catch (IllegalArgumentException ex) {
			// The decoder's message quotes the offending character, so it is not passed on.
			throw new IllegalArgumentException("JWT_SECRET is not valid base64." + HOW_TO_GENERATE);
		}
		if (key.length < MIN_SECRET_BYTES) {
			throw new IllegalArgumentException("JWT_SECRET must decode to at least " + MIN_SECRET_BYTES
					+ " bytes (256 bits), but it has " + key.length + "." + HOW_TO_GENERATE);
		}
		return key;
	}

	/** Never prints the secret, so the properties can be logged safely. */
	@Override
	public String toString() {
		return "JwtProperties[secret=****, accessTtl=" + accessTtl + "]";
	}

}
