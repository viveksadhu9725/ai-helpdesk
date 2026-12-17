package io.github.viveksadhu9725.helpdesk.ticket;

import io.github.viveksadhu9725.helpdesk.category.Category;
import io.github.viveksadhu9725.helpdesk.ticket.dto.AiClassificationResponse;
import io.github.viveksadhu9725.helpdesk.ticket.dto.AiClassificationResponse.SuggestedCategory;
import io.github.viveksadhu9725.helpdesk.ticket.dto.TicketResponse;
import io.github.viveksadhu9725.helpdesk.ticket.dto.TicketResponse.AssigneeRef;
import io.github.viveksadhu9725.helpdesk.ticket.dto.TicketResponse.CategoryRef;
import io.github.viveksadhu9725.helpdesk.ticket.dto.TicketResponse.CustomerRef;
import io.github.viveksadhu9725.helpdesk.user.User;

/** Converts tickets to API responses, so the entity never leaves the service layer. */
public final class TicketMapper {

	private TicketMapper() {
	}

	/**
	 * Reads category, customer and assignee, so they should already be loaded with the ticket.
	 *
	 * @param commentCount only the comments the caller may see
	 */
	public static TicketResponse toResponse(Ticket ticket, long commentCount) {
		return new TicketResponse(ticket.getId(), ticket.getNumber(), ticket.getTitle(), ticket.getDescription(),
				ticket.getStatus(), ticket.getPriority(), category(ticket.getCategory()),
				customer(ticket.getCustomer()), assignee(ticket.getAssignee()), ticket.getFirstResponseDueAt(),
				ticket.getResolutionDueAt(), ticket.getFirstRespondedAt(), ticket.getResolvedAt(),
				ticket.getClosedAt(), ticket.isFirstResponseBreached(), ticket.isResolutionBreached(),
				ticket.getEscalatedAt(), ticket.getEscalationReason(), commentCount, ticket.getCreatedAt(),
				ticket.getUpdatedAt(), ticket.getVersion());
	}

	/**
	 * What the AI suggested for a ticket. Reads the suggested category, so it should already be loaded
	 * with the ticket ({@link TicketRepository#findWithAiSuggestionById}).
	 */
	public static AiClassificationResponse toAiClassification(Ticket ticket) {
		Category suggested = ticket.getAiSuggestedCategory();
		return new AiClassificationResponse(ticket.getId(), ticket.getAiSuggestionStatus(),
				suggested == null ? null
						: new SuggestedCategory(suggested.getId(), suggested.getName(), suggested.isActive()),
				ticket.getAiSuggestedPriority(), ticket.getAiConfidence(), ticket.getAiClassifiedAt());
	}

	private static CategoryRef category(Category category) {
		return category == null ? null : new CategoryRef(category.getId(), category.getName());
	}

	private static CustomerRef customer(User customer) {
		return new CustomerRef(customer.getId(), customer.getFullName(), customer.getEmail());
	}

	private static AssigneeRef assignee(User assignee) {
		return assignee == null ? null : new AssigneeRef(assignee.getId(), assignee.getFullName());
	}

}
