package io.github.viveksadhu9725.helpdesk.ticket;

import java.util.HashMap;
import java.util.Map;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Puts the changes of one transaction together into one {@link TicketAction} for each ticket. */
@Component
class TicketActionCollector {

	private final ApplicationEventPublisher events;

	TicketActionCollector(ApplicationEventPublisher events) {
		this.events = events;
	}

	@EventListener
	void collect(TicketChange change) {
		Map<Long, TicketAction> actions = OpenActions.ofCurrentTransaction().byTicket;
		TicketAction action = actions.get(change.ticketId());
		if (action == null) {
			action = new TicketAction(change.ticketId());
			actions.put(change.ticketId(), action);
			events.publishEvent(action);
		}
		action.add(change);
	}

	/**
	 * Has nothing to do at the end of the transaction. It is registered there because Spring then keeps
	 * it exactly as long as the transaction, and apart from any other one.
	 */
	private static final class OpenActions implements TransactionSynchronization {

		private final Map<Long, TicketAction> byTicket = new HashMap<>();

		static OpenActions ofCurrentTransaction() {
			for (TransactionSynchronization registered : TransactionSynchronizationManager.getSynchronizations()) {
				if (registered instanceof OpenActions open) {
					return open;
				}
			}
			OpenActions open = new OpenActions();
			TransactionSynchronizationManager.registerSynchronization(open);
			return open;
		}

	}

}
