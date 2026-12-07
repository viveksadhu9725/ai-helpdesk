package io.github.viveksadhu9725.helpdesk.ticket;

/**
 * What can happen to a ticket. The comments say what the old and the new value of such an event are.
 * People and categories are written as {@code name (#id)}: readable, and still clear after a rename.
 */
public enum TicketEventType {

	/** null, OPEN. */
	CREATED,

	/** Both are status names. */
	STATUS_CHANGED,

	/** The previous and the new assignee; null for nobody. */
	ASSIGNED,

	/** Both are priority names. */
	PRIORITY_CHANGED,

	/** The previous and the new category; null for none. */
	CATEGORY_CHANGED,

	/** null, and which texts changed: title, description or both. Not the texts themselves. */
	FIELDS_CHANGED,

	/** null, and PUBLIC or INTERNAL. Never the text. */
	COMMENTED,

	/**
	 * Both null. By the customer, with the reason on the ticket, or by the system after a missed
	 * deadline. A new priority has an event of its own.
	 */
	ESCALATED,

	/** null, and the name of the {@link SlaDeadline}. Always by the system. */
	SLA_BREACHED,

	/** Not used yet. */
	AI_CLASSIFIED,

	/** Not used yet. */
	AI_SUGGESTION_ACCEPTED,

	/** Not used yet. */
	MARKED_DUPLICATE

}
