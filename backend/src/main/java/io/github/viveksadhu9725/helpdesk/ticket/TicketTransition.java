package io.github.viveksadhu9725.helpdesk.ticket;

import java.util.Set;

/**
 * One allowed step of the workflow.
 *
 * @param actors who may take it
 * @param effects what else changes on the ticket
 */
record TicketTransition(TicketStatus from, TicketStatus to, Set<TicketActor> actors, Set<Effect> effects) {

	enum Effect {

		/** Whoever starts the work owns the ticket, unless it already has an assignee. */
		ASSIGN_ACTOR_IF_UNASSIGNED,

		SET_RESOLVED_AT,

		/** The solution did not hold. Customers can only do this within the reopen window. */
		REOPEN,

		SET_CLOSED_AT

	}

}
