package io.github.viveksadhu9725.helpdesk.user;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PasswordPolicyTest {

	private final PasswordPolicy policy = new PasswordPolicy();

	@Test
	void sevenCharactersIsTooShort() {
		assertThat(policy.violations("abcdef1")).containsExactly("Password must be at least 8 characters long.");
	}

	@Test
	void eightCharactersIsAccepted() {
		assertThat(policy.violations("abcdefg1")).isEmpty();
	}

	@Test
	void seventyTwoCharactersIsAccepted() {
		assertThat(policy.violations("a".repeat(71) + "1")).isEmpty();
	}

	@Test
	void seventyThreeCharactersIsTooLong() {
		assertThat(policy.violations("a".repeat(72) + "1"))
			.containsExactly("Password must be at most 72 characters long.");
	}

	@Test
	void lettersOnlyNeedsADigit() {
		assertThat(policy.violations("onlyletters")).containsExactly("Password must contain at least one digit.");
	}

	@Test
	void digitsOnlyNeedsALetter() {
		assertThat(policy.violations("1234567890")).containsExactly("Password must contain at least one letter.");
	}

	@Test
	void emptyPasswordReportsEveryRuleItBreaks() {
		assertThat(policy.violations("")).containsExactly(
				"Password must be at least 8 characters long.",
				"Password must contain at least one letter.",
				"Password must contain at least one digit.");
	}

	@Test
	void nullPasswordIsRequired() {
		assertThat(policy.violations(null)).containsExactly("Password is required.");
	}

	@ParameterizedTest
	@ValueSource(strings = { "correct horse 9", " leading1space", "trailing space1 " })
	void spacesAreAllowed(String password) {
		assertThat(policy.violations(password)).isEmpty();
	}

	@Test
	void onlySpacesHasNoLetterOrDigit() {
		assertThat(policy.violations("          ")).containsExactly(
				"Password must contain at least one letter.",
				"Password must contain at least one digit.");
	}

	@ParameterizedTest
	@ValueSource(strings = { "pässwört1", "пароль123", "पासवर्ड12345" })
	void lettersFromAnyAlphabetCount(String password) {
		assertThat(policy.violations(password)).isEmpty();
	}

	@Test
	void emojiCountsAsOneCharacter() {
		// 6 emoji + "a1" = 8 characters, although Java stores each emoji as two chars.
		assertThat(policy.violations("🙂".repeat(6) + "a1")).isEmpty();
		assertThat(policy.violations("🙂".repeat(5) + "a1"))
			.containsExactly("Password must be at least 8 characters long.");
	}

	@Test
	void passwordOverSeventyTwoBytesIsRejectedEvenWithinTheCharacterLimit() {
		// 40 characters, but "é" takes 2 bytes in UTF-8: 39 * 2 + 1 = 79 bytes. BCrypt only uses 72.
		assertThat(policy.violations("é".repeat(39) + "1")).containsExactly(
				"Password must be at most 72 bytes in UTF-8. Letters outside English (such as é or अ) take 2 to 4 bytes each.");
	}

	@Test
	void isValidMatchesAnEmptyViolationList() {
		assertThat(policy.isValid("abcdefg1")).isTrue();
		assertThat(policy.isValid("abcdefgh")).isFalse();
	}

}
