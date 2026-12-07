package io.github.viveksadhu9725.helpdesk.ticket.dto;

import io.github.viveksadhu9725.helpdesk.ticket.TicketStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

/**
 * Moves a ticket to another status.
 *
 * @param note will become a comment. Tickets have no comments yet, so the service refuses it. The
 * field exists already because unknown fields are ignored, and a note must not get lost silently.
 */
public record ChangeStatusRequest(
		@Schema(example = "IN_PROGRESS")
		@NotNull(message = "Status is required.")
		TicketStatus status,

		@Schema(nullable = true, description = "Not supported yet: any value gets a 400. Will become a comment.")
		String note) {

	/** Leaves out the note, so a request can be logged safely. */
	@Override
	public String toString() {
		return "ChangeStatusRequest[status=" + status + "]";
	}

}
