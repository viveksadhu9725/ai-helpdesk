package io.github.viveksadhu9725.helpdesk.ticket.dto;

import java.time.Instant;

import io.github.viveksadhu9725.helpdesk.sla.Priority;
import io.github.viveksadhu9725.helpdesk.ticket.TicketStatus;
import io.swagger.v3.oas.annotations.media.Schema;

/** A ticket as the API returns it, to customers as well as to agents. */
public record TicketResponse(
		@Schema(example = "1042")
		Long id,

		@Schema(example = "HD-1042", description = "The number people use. Never changes.")
		String number,

		@Schema(example = "Fee receipt shows the wrong amount")
		String title,

		@Schema(example = "I paid 12,000 on 1 December, but the receipt says 10,000.")
		String description,

		TicketStatus status,

		Priority priority,

		@Schema(nullable = true)
		CategoryRef category,

		CustomerRef customer,

		@Schema(nullable = true, description = "The agent working on the ticket, or null")
		AssigneeRef assignee,

		@Schema(description = "When the first answer is due")
		Instant firstResponseDueAt,

		@Schema(description = "When the ticket must be resolved")
		Instant resolutionDueAt,

		@Schema(nullable = true)
		Instant firstRespondedAt,

		@Schema(nullable = true)
		Instant resolvedAt,

		@Schema(nullable = true)
		Instant closedAt,

		@Schema(description = "Whether the first-response deadline was missed")
		boolean firstResponseBreached,

		@Schema(description = "Whether the resolution deadline was missed")
		boolean resolutionBreached,

		@Schema(nullable = true, description = "When the customer escalated the ticket, or null")
		Instant escalatedAt,

		@Schema(nullable = true, example = "The exam is tomorrow and I still can't log in.")
		String escalationReason,

		@Schema(example = "3", description = "How many comments the caller can read. Internal ones count only for "
				+ "agents and admins.")
		long commentCount,

		Instant createdAt,

		Instant updatedAt,

		@Schema(example = "0", description = "Goes up with every change of the ticket. A comment raises it only if it is the "
				+ "first response or moves the ticket back to IN_PROGRESS. Send it back when you change the ticket.")
		long version) {

	@Schema(name = "TicketCategory")
	public record CategoryRef(@Schema(example = "2") Long id, @Schema(example = "Billing / Fees") String name) {
	}

	@Schema(name = "TicketCustomer")
	public record CustomerRef(@Schema(example = "7") Long id, @Schema(example = "Asha Patel") String fullName,
			@Schema(example = "asha@example.com") String email) {
	}

	/** Without the email: customers see who works on their ticket, not how to reach them directly. */
	@Schema(name = "TicketAssignee")
	public record AssigneeRef(@Schema(example = "3") Long id, @Schema(example = "Ravi Kumar") String fullName) {
	}

}
