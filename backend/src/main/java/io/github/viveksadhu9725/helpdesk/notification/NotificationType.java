package io.github.viveksadhu9725.helpdesk.notification;

/**
 * What a notification is about, and whether it is also sent by email. An email is for something that
 * needs an answer, a decision or a look now; the rest can wait until the person opens the app.
 */
public enum NotificationType {

	// --- for the customer of the ticket ---

	TICKET_RESOLVED(true),

	/** By itself, after the customer did not react. The email about the solution came before it. */
	TICKET_AUTO_CLOSED(false),

	/** By an admin. */
	TICKET_CLOSED(true),

	/** The team waits for the customer. */
	TICKET_WAITING(true),

	TEAM_REPLIED(true),

	TICKET_IN_PROGRESS(false),

	/** Somebody of the team has the ticket now. */
	AGENT_ASSIGNED(false),

	/** By the system, after a missed deadline. */
	PRIORITY_RAISED(false),

	// --- for the team ---

	ASSIGNED_TO_YOU(true),

	CUSTOMER_ESCALATED(true),

	DEADLINE_MISSED(true),

	TICKET_REOPENED(true),

	CUSTOMER_REPLIED(true),

	INTERNAL_NOTE(false);

	private final boolean emailed;

	NotificationType(boolean emailed) {
		this.emailed = emailed;
	}

	public boolean isEmailed() {
		return emailed;
	}

}
