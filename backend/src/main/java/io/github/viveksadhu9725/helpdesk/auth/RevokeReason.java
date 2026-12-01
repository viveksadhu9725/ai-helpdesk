package io.github.viveksadhu9725.helpdesk.auth;

/** Why a refresh token stopped being usable. Stored in {@code refresh_tokens.revoke_reason}. */
public enum RevokeReason {

	/** Used once and replaced by the next token of its family. The normal case. */
	ROTATED,

	/** The user logged out. */
	LOGOUT,

	/** An already rotated token was presented again, so its family is treated as stolen. */
	REUSE_DETECTED,

	/** The user was disabled while the token was still valid. */
	USER_DISABLED,

	/** An admin changed the user's role, so the user signs in again and gets a token with the new role. */
	ROLE_CHANGED,

	/** The user changed their password; every other session of theirs ends. */
	PASSWORD_CHANGED

}
