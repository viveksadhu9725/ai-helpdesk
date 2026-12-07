package io.github.viveksadhu9725.helpdesk.ticket;

import io.github.viveksadhu9725.helpdesk.ticket.dto.TicketEventResponse;
import io.github.viveksadhu9725.helpdesk.ticket.dto.TicketEventResponse.ActorRef;
import io.github.viveksadhu9725.helpdesk.user.User;

/** Converts events to API responses, so the entity never leaves the service layer. */
final class TicketEventMapper {

	private TicketEventMapper() {
	}

	static TicketEventResponse toResponse(TicketEvent event) {
		User actor = event.getActor();
		return new TicketEventResponse(event.getId(), event.getType(),
				actor == null ? null : new ActorRef(actor.getId(), actor.getFullName(), event.getActorRole()),
				event.getOldValue(), event.getNewValue(), event.getCreatedAt());
	}

}
