package io.github.viveksadhu9725.helpdesk.ticket.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Who should work on a ticket.
 *
 * @param assigneeId null unassigns the ticket. It must be in the JSON, even as null: a client that
 * forgets the field should get an error, not an unassigned ticket.
 * @param version optional; when sent, it must be the ticket's current version, unless the ticket
 * already has this assignee
 */
public record AssignTicketRequest(
		@Schema(example = "3", nullable = true, requiredMode = Schema.RequiredMode.REQUIRED,
				description = "An active agent or admin, or null to unassign. Must be sent.")
		@JsonProperty(required = true)
		Long assigneeId,

		@Schema(example = "0", nullable = true,
				description = "The version you last read. If sent and the ticket has changed since, the answer is 409, "
						+ "unless it already has this assignee.")
		Long version) {
}
