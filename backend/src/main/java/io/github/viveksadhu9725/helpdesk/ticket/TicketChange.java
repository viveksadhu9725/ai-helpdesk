package io.github.viveksadhu9725.helpdesk.ticket;

import java.time.Instant;

import io.github.viveksadhu9725.helpdesk.user.Role;
import io.github.viveksadhu9725.helpdesk.user.User;

/**
 * Something that happened to a ticket, as a Spring event (see {@link TicketChangePublisher}).
 *
 * @param actorId who did it; null for the system
 * @param actorRole their role at that moment; null for the system
 * @param oldValue see {@link TicketEventType}, like {@code newValue}
 */
record TicketChange(Long ticketId, TicketEventType type, Long actorId, Role actorRole, String oldValue,
		String newValue, Instant at) {

	/** @param actor null for the system */
	static TicketChange of(Long ticketId, TicketEventType type, User actor, String oldValue, String newValue,
			Instant at) {
		return new TicketChange(ticketId, type, actor == null ? null : actor.getId(),
				actor == null ? null : actor.getRole(), oldValue, newValue, at);
	}

	TicketChange on(Long ticketId) {
		return new TicketChange(ticketId, type, actorId, actorRole, oldValue, newValue, at);
	}

}
