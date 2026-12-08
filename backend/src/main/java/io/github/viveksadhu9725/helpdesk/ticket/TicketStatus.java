package io.github.viveksadhu9725.helpdesk.ticket;

/**
 * Where a ticket is in its life. Every ticket starts {@link #OPEN}.
 *
 * <p>The order of the constants is the order of the workflow, and lists sorted by status use it.
 * Stored by name; the database only accepts these five values (check constraint
 * {@code tickets_status_check}), so renaming a constant needs a migration.
 */
public enum TicketStatus {

	/** Raised, nobody is working on it yet. */
	OPEN,

	IN_PROGRESS,

	/** An agent asked the customer something and waits for the answer. */
	WAITING_ON_CUSTOMER,

	/** An agent considers it solved; the customer can still reopen it. */
	RESOLVED,

	CLOSED;

	/** Whether the team still has work to do. Only these tickets can miss a deadline. */
	boolean isActive() {
		return this != RESOLVED && this != CLOSED;
	}

}
