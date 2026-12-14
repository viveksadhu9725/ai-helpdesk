package io.github.viveksadhu9725.helpdesk.user;

/**
 * Which accounts several people sign in with, because their password is published on purpose.
 *
 * <p>Only the demo has any: its customer and agent passwords are printed next to the live address,
 * which is what lets a visitor look around without signing up. The cost is that the accounts belong
 * to nobody, so a password that can be changed is a password one visitor can take away from
 * everybody else until the data is reset. Their passwords are therefore fixed - see
 * {@code AuthService.changePassword}.
 *
 * <p>A normal installation shares nothing, and says so with a bean of its own rather than by having
 * none (see {@code SharedAccountsConfig}).
 */
public interface SharedAccounts {

	/**
	 * @param normalizedEmail an email as it is stored, so already trimmed and lower case (see
	 * {@link EmailNormalizer})
	 * @return whether this account's password is published and must stay as it is
	 */
	boolean isShared(String normalizedEmail);

}
