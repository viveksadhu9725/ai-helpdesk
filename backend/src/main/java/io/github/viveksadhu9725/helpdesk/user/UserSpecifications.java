package io.github.viveksadhu9725.helpdesk.user;

import java.util.Locale;

import org.springframework.data.jpa.domain.PredicateSpecification;

/** The filters of the admin user list, as specifications that can be combined freely. */
final class UserSpecifications {

	/** The escape character for LIKE patterns, so a search for "50%" or "a_b" finds exactly that. */
	private static final char ESCAPE = '\\';

	private UserSpecifications() {
	}

	static PredicateSpecification<User> hasRole(Role role) {
		return (user, builder) -> builder.equal(user.get("role"), role);
	}

	static PredicateSpecification<User> isActive(boolean active) {
		return (user, builder) -> builder.equal(user.get("active"), active);
	}

	/**
	 * The email or the full name contains the text, ignoring case. Emails are stored lowercase
	 * already, so only the name needs {@code lower()}. A contains-search can't use an index; that
	 * is fine for the number of staff and customers one organization has.
	 */
	static PredicateSpecification<User> emailOrNameContains(String text) {
		String pattern = "%" + escapeLike(text.toLowerCase(Locale.ROOT)) + "%";
		return (user, builder) -> builder.or(builder.like(user.get("email"), pattern, ESCAPE),
				builder.like(builder.lower(user.get("fullName")), pattern, ESCAPE));
	}

	/** {@code %} and {@code _} are wildcards in LIKE; the user means them literally. */
	static String escapeLike(String text) {
		return text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
	}

}
