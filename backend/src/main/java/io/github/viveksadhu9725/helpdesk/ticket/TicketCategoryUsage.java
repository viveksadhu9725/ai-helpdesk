package io.github.viveksadhu9725.helpdesk.ticket;

import org.springframework.stereotype.Component;

import io.github.viveksadhu9725.helpdesk.category.CategoryUsage;

/** A category is in use as long as any ticket, open or closed, has it or had it suggested. */
@Component
class TicketCategoryUsage implements CategoryUsage {

	private final TicketRepository tickets;

	TicketCategoryUsage(TicketRepository tickets) {
		this.tickets = tickets;
	}

	@Override
	public boolean isInUse(long categoryId) {
		return tickets.refersToCategory(categoryId);
	}

}
