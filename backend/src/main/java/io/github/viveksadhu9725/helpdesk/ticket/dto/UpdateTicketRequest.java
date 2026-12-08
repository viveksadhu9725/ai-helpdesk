package io.github.viveksadhu9725.helpdesk.ticket.dto;

import org.hibernate.validator.constraints.CodePointLength;

import io.github.viveksadhu9725.helpdesk.sla.Priority;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/**
 * A partial update: a missing (or null) field is left unchanged. The texts follow the same rules as
 * in {@link CreateTicketRequest}. The service decides who may send which field.
 *
 * @param version the version the change is based on
 */
public record UpdateTicketRequest(
		@Schema(example = "Fee receipt shows the wrong amount", nullable = true, minLength = 5, maxLength = 150,
				description = "Only the customer, while the ticket is OPEN")
		@CodePointLength(min = 5, max = 150, message = "Title must be 5 to 150 characters long.")
		@Pattern(regexp = CreateTicketRequest.STORABLE, message = "Title must not contain invalid characters.")
		String title,

		@Schema(example = "I paid 12,000 on 1 December, but the receipt says 10,000.", nullable = true, minLength = 10,
				maxLength = 5000, description = "Only the customer, while the ticket is OPEN")
		@CodePointLength(min = 10, max = 5000, message = "Description must be 10 to 5000 characters long.")
		@Pattern(regexp = CreateTicketRequest.STORABLE, message = "Description must not contain invalid characters.")
		String description,

		@Schema(example = "HIGH", nullable = true,
				description = "Only agents and admins, until the ticket is CLOSED. Changes the due times, "
						+ "unless it is RESOLVED.")
		Priority priority,

		@Schema(example = "2", nullable = true,
				description = "Only agents and admins, until the ticket is CLOSED. An active category.")
		Long categoryId,

		@Schema(example = "0", description = "The version you last read. If the ticket has changed since, the answer is 409.")
		@NotNull(message = "Version is required.")
		Long version) {

	public UpdateTicketRequest {
		title = title == null ? null : title.strip();
		description = description == null ? null : description.strip();
	}

	/** Leaves out the customer's own words, so a request can be logged safely. */
	@Override
	public String toString() {
		return "UpdateTicketRequest[priority=" + priority + ", categoryId=" + categoryId + ", version=" + version + "]";
	}

}
