package io.github.viveksadhu9725.helpdesk.common.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * How passwords are hashed. Kept apart from {@link SecurityConfig} because it is not about HTTP:
 * the admin seeder and the sign-up code need it, with or without a web layer.
 */
@Configuration(proxyBeanMethods = false)
public class PasswordConfig {

	/**
	 * BCrypt work factor: each step doubles the time to compute one hash. 12 takes a few hundred
	 * milliseconds, slow enough to make guessing expensive, fast enough for a login. The factor is
	 * stored inside each hash, so it can be raised later without breaking existing passwords.
	 */
	static final int BCRYPT_STRENGTH = 12;

	@Bean
	public PasswordEncoder passwordEncoder() {
		return new BCryptPasswordEncoder(BCRYPT_STRENGTH);
	}

}
