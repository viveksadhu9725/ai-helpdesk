package io.github.viveksadhu9725.helpdesk.ticket;

import java.time.Instant;

import io.github.viveksadhu9725.helpdesk.user.Role;
import io.github.viveksadhu9725.helpdesk.user.User;

/**
 * Something that happened to a ticket, as a Spring event (see {@link TicketChangePublisher}). Other
 * packages listen to {@link TicketAction} instead, which puts together what belongs together.
 *
 * @param actorId who did it; null for the system
 * @param actorRole their role at that moment; null for the system
 * @param oldValue see {@link TicketEventType}, like {@code newValue}
 * @param assigneeId who has the ticket now, after the change; null for nobody
 */
record TicketChange(Long ticketId, TicketEventType type, Long actorId, Role actorRole, String oldValue,
		String newValue, Instant at, Long assigneeId) {

	/** The new value of COMMENTED. */
	static final String PUBLIC = "PUBLIC";

	/** The new value of COMMENTED. */
	static final String INTERNAL = "INTERNAL";

	/**
	 * Not yet connected to a ticket, see {@link #on}.
	 *
	 * @param actor null for the system
	 */
	static TicketChange of(TicketEventType type, User actor, String oldValue, String newValue, Instant at) {
		return new TicketChange(null, type, actor == null ? null : actor.getId(),
				actor == null ? null : actor.getRole(), oldValue, newValue, at, null);
	}

	/** @param ticket already saved, and as it is after the change */
	TicketChange on(Ticket ticket) {
		return new TicketChange(ticket.getId(), type, actorId, actorRole, oldValue, newValue, at,
				ticket.getAssignee() == null ? null : ticket.getAssignee().getId());
	}

}
