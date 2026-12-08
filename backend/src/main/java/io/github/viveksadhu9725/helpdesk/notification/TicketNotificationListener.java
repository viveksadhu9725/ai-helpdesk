package io.github.viveksadhu9725.helpdesk.notification;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import io.github.viveksadhu9725.helpdesk.ticket.TicketAction;

/**
 * Hears what happened to a ticket after the commit, so a change that is rolled back is never announced.
 * The work itself is done by {@link TicketNotifier} on another thread.
 */
@Component
class TicketNotificationListener {

	private static final Logger log = LoggerFactory.getLogger(TicketNotificationListener.class);

	private final TicketNotifier notifier;

	TicketNotificationListener(TicketNotifier notifier) {
		this.notifier = notifier;
	}

	@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
	void onTicketAction(TicketAction action) {
		try {
			notifier.tellPeople(action);
		}
		catch (TaskRejectedException ex) {
			// Spring would log it too, but without saying which ticket it was.
			log.error("Nobody was notified about {}, because the queue is full or the app is stopping", action, ex);
		}
	}

}
