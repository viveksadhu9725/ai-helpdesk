package io.github.viveksadhu9725.helpdesk.ticket;

import java.util.List;

/** An entity that knows what happened to a ticket since it was last saved. */
interface TicketChangeSource {

	/** Hands over the changes, each one only once. */
	List<TicketChange> takeChanges();

}
