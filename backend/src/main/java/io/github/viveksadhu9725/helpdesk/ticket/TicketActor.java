package io.github.viveksadhu9725.helpdesk.ticket;

import io.github.viveksadhu9725.helpdesk.user.User;

/** Who is changing a ticket, seen from that ticket. */
public enum TicketActor {

	/** The customer the ticket belongs to. */
	OWNER,

	/** May do nothing. Services already answer "not found" before it comes to that. */
	OTHER_CUSTOMER,

	AGENT,

	ADMIN,

	/** The application itself: scheduled jobs and automatic reactions. */
	SYSTEM;

	/**
	 * The current role decides: a former customer who is an agent now acts as an agent, also on the
	 * tickets they once raised.
	 */
	static TicketActor of(User user, Ticket ticket) {
		return switch (user.getRole()) {
			case ADMIN -> ADMIN;
			case AGENT -> AGENT;
			case CUSTOMER -> user.equals(ticket.getCustomer()) ? OWNER : OTHER_CUSTOMER;
		};
	}

}
