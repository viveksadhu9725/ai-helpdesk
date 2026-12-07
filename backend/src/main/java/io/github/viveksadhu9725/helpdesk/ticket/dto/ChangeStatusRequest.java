package io.github.viveksadhu9725.helpdesk.ticket.dto;

import org.hibernate.validator.constraints.CodePointLength;

import io.github.viveksadhu9725.helpdesk.ticket.TicketStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/**
 * Moves a ticket to another status.
 *
 * @param note why; saved as a comment together with the new status
 * @param internal whether the note is an internal comment
 */
public record ChangeStatusRequest(
		@Schema(example = "IN_PROGRESS")
		@NotNull(message = "Status is required.")
		TicketStatus status,

		@Schema(example = "I'm looking into it now.", nullable = true, minLength = 1, maxLength = 5000,
				description = "Saved as a comment. The customer can read it unless `internal` is true.")
		@CodePointLength(min = 1, max = 5000, message = "Note must be 1 to 5000 characters long.")
		@Pattern(regexp = CreateTicketRequest.STORABLE, message = "Note must not contain invalid characters.")
		@Pattern(regexp = CreateCommentRequest.NOT_INVISIBLE, message = "Note must not be blank.")
		String note,

		@Schema(example = "false", nullable = true, description = "true hides the note from the customer. Agents and "
				+ "admins only, and only together with a note.")
		Boolean internal) {

	public ChangeStatusRequest {
		note = note == null ? null : note.strip();
	}

	/** Leaves out the note, so a request can be logged safely. */
	@Override
	public String toString() {
		return "ChangeStatusRequest[status=" + status + ", internal=" + internal + "]";
	}

}
