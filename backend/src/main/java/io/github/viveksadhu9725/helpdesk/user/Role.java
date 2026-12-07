package io.github.viveksadhu9725.helpdesk.user;

/**
 * What a user is allowed to do. Stored by name in {@code users.role}; the database only accepts
 * these three values (check constraint {@code users_role_check}), so renaming a constant needs a
 * migration.
 */
public enum Role {

	/** Raises tickets and sees only their own. */
	CUSTOMER,

	/** Works on every ticket. */
	AGENT,

	/** Everything an agent can do, plus managing users and settings. */
	ADMIN;

	/** Agents and admins: they work on every ticket, not just their own. */
	public boolean isStaff() {
		return this == AGENT || this == ADMIN;
	}

}
