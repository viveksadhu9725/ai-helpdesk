package io.github.viveksadhu9725.helpdesk.user;

import java.util.Locale;
import java.util.Objects;

/**
 * Brings an email address into the one form the application stores and looks up: no surrounding
 * whitespace, lowercase. Every email that enters the system (sign-up, login, admin seeding, user
 * admin) goes through here, so " Asha@Example.com" and "asha@example.com" are the same account.
 *
 * <p>{@link Locale#ROOT} matters: with the default locale on a Turkish machine,
 * {@code "ADMIN".toLowerCase()} gives "admın" with a dotless i, a different address.
 */
public final class EmailNormalizer {

	private EmailNormalizer() {
	}

	public static String normalize(String email) {
		Objects.requireNonNull(email, "email must not be null");
		return email.strip().toLowerCase(Locale.ROOT);
	}

}
