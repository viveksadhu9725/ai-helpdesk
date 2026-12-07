package io.github.viveksadhu9725.helpdesk.ticket;

/** How a comment was written. Stored by name; the database only accepts these values. */
public enum CommentSource {

	HUMAN,

	/** An agent sent a reply that was suggested to them. Nothing creates these yet. */
	AI_ASSISTED,

	/** Written by the application itself, so it has no author. */
	SYSTEM

}
