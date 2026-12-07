package io.github.viveksadhu9725.helpdesk.ticket.dto;

import java.time.Instant;

import io.github.viveksadhu9725.helpdesk.ticket.TicketEventType;
import io.github.viveksadhu9725.helpdesk.user.Role;
import io.swagger.v3.oas.annotations.media.Schema;

/** One entry in the history of a ticket, for agents and admins. */
public record TicketEventResponse(
		@Schema(example = "512")
		Long id,

		@Schema(example = "ASSIGNED")
		TicketEventType type,

		@Schema(nullable = true, description = "Who did it; null for the system")
		ActorRef actor,

		@Schema(example = "Meera Joshi (#4)", nullable = true, description = "The value before; depends on the type")
		String oldValue,

		@Schema(example = "Ravi Shah (#3)", nullable = true, description = "The value after; depends on the type")
		String newValue,

		Instant createdAt) {

	@Schema(name = "TicketEventActor")
	public record ActorRef(@Schema(example = "3") Long id, @Schema(example = "Ravi Shah") String fullName,
			@Schema(description = "The person's role at the time") Role role) {
	}

}
