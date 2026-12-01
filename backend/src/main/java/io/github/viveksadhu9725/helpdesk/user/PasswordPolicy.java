package io.github.viveksadhu9725.helpdesk.user;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Component;

/**
 * The rules a new password must follow: 8 to 72 characters with at least one letter and one
 * digit. Used wherever a password is set (sign-up, admin seeding), so every path gives the same
 * answer and the same messages.
 *
 * <p>Characters are counted as Unicode code points, so an emoji counts as one character. The
 * upper limit exists because BCrypt only reads the first 72 <em>bytes</em> of a password (and
 * Spring Security refuses to hash anything longer). A password written in, say, Devanagari can
 * stay under 72 characters but go over 72 bytes, so the byte length is checked as well.
 */
@Component
public class PasswordPolicy {

	public static final int MIN_LENGTH = 8;

	public static final int MAX_LENGTH = 72;

	private static final int MAX_BYTES = 72;

	/**
	 * Checks a raw password against every rule.
	 *
	 * @return a message for each broken rule, in a fixed order; empty when the password is valid
	 */
	public List<String> violations(String password) {
		if (password == null) {
			return List.of("Password is required.");
		}
		List<String> violations = new ArrayList<>();
		int length = password.codePointCount(0, password.length());
		if (length < MIN_LENGTH) {
			violations.add("Password must be at least " + MIN_LENGTH + " characters long.");
		}
		else if (length > MAX_LENGTH) {
			violations.add("Password must be at most " + MAX_LENGTH + " characters long.");
		}
		else if (password.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
			violations.add("Password must be at most " + MAX_BYTES + " bytes in UTF-8. "
					+ "Letters outside English (such as é or अ) take 2 to 4 bytes each.");
		}
		if (password.codePoints().noneMatch(Character::isLetter)) {
			violations.add("Password must contain at least one letter.");
		}
		if (password.codePoints().noneMatch(Character::isDigit)) {
			violations.add("Password must contain at least one digit.");
		}
		return List.copyOf(violations);
	}

	public boolean isValid(String password) {
		return violations(password).isEmpty();
	}

}
