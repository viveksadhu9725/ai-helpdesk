package io.github.viveksadhu9725.helpdesk.ticket.dto;

import java.math.BigDecimal;
import java.time.Instant;

import io.github.viveksadhu9725.helpdesk.sla.Priority;
import io.github.viveksadhu9725.helpdesk.ticket.AiSuggestionStatus;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * What the AI suggested for a ticket, and what became of it.
 *
 * <p>{@code NONE} is a perfectly good answer and not a 404: it means nobody has asked the AI about
 * this ticket, which is what every ticket looks like on a deployment running without an AI service.
 */
public record AiClassificationResponse(

		@Schema(example = "1042")
		Long ticketId,

		@Schema(description = "NONE: never asked. PENDING: asked, no answer yet. SUGGESTED: waiting for an "
				+ "agent to accept or reject it. ACCEPTED or REJECTED: an agent decided, or the system applied "
				+ "it by itself. FAILED: the AI was asked and could not answer.")
		AiSuggestionStatus status,

		@Schema(nullable = true, description = "The category the AI chose, or null when it found none that "
				+ "fits or was never asked")
		SuggestedCategory suggestedCategory,

		@Schema(nullable = true, description = "The priority the AI chose, or null when it was never asked")
		Priority suggestedPriority,

		@Schema(nullable = true, example = "0.880",
				description = "How sure the AI was of the category, from 0 to 1. From 0.85 the system may "
						+ "apply the suggestion by itself, if an admin has switched that on.")
		BigDecimal confidence,

		@Schema(nullable = true, description = "When the AI last answered about this ticket, or last tried "
				+ "and failed")
		Instant classifiedAt) {

	@Schema(name = "SuggestedCategory")
	public record SuggestedCategory(@Schema(example = "2") Long id, @Schema(example = "Billing / Fees") String name,
			@Schema(description = "Inactive categories can no longer be accepted") boolean active) {
	}

}
