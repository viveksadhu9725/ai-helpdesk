package io.github.viveksadhu9725.helpdesk.user;

import java.util.Locale;

import org.springframework.data.jpa.domain.PredicateSpecification;

import io.github.viveksadhu9725.helpdesk.common.persistence.LikePatterns;

/** The filters of the admin user list, as specifications that can be combined freely. */
final class UserSpecifications {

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
		String pattern = LikePatterns.contains(text.toLowerCase(Locale.ROOT));
		return (user, builder) -> builder.or(builder.like(user.get("email"), pattern, LikePatterns.ESCAPE),
				builder.like(builder.lower(user.get("fullName")), pattern, LikePatterns.ESCAPE));
	}

}
