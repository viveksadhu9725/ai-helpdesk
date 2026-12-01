package io.github.viveksadhu9725.helpdesk.common.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;

class PasswordConfigTest {

	private final PasswordEncoder encoder = new PasswordConfig().passwordEncoder();

	@Test
	void hashesWithBcryptStrengthTwelve() {
		String hash = encoder.encode("abcdefg1");

		// "$2a$" marks BCrypt, "12$" the cost: 2^12 rounds.
		assertThat(hash).startsWith("$2a$12$").hasSize(60);
	}

	@Test
	void hashMatchesOnlyTheOriginalPassword() {
		String hash = encoder.encode("abcdefg1");

		assertThat(encoder.matches("abcdefg1", hash)).isTrue();
		assertThat(encoder.matches("abcdefg2", hash)).isFalse();
	}

	@Test
	void samePasswordGetsADifferentHashEachTime() {
		// A random salt per hash means equal passwords can't be spotted in the table.
		assertThat(encoder.encode("abcdefg1")).isNotEqualTo(encoder.encode("abcdefg1"));
	}

}
