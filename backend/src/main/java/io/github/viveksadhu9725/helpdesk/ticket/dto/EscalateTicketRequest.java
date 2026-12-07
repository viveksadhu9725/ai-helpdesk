package io.github.viveksadhu9725.helpdesk.ticket.dto;

import org.hibernate.validator.constraints.CodePointLength;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/** Why the customer can't wait any longer. Surrounding whitespace is removed before validation. */
public record EscalateTicketRequest(
		@Schema(example = "The exam is tomorrow and I still can't log in.", minLength = 10, maxLength = 500)
		@NotNull(message = "Reason is required.")
		@CodePointLength(min = 10, max = 500, message = "Reason must be 10 to 500 characters long.")
		@Pattern(regexp = CreateTicketRequest.STORABLE, message = "Reason must not contain invalid characters.")
		String reason) {

	public EscalateTicketRequest {
		reason = reason == null ? null : reason.strip();
	}

	/** Leaves out the customer's own words, so a request can be logged safely. */
	@Override
	public String toString() {
		return "EscalateTicketRequest[]";
	}

}
