package io.github.viveksadhu9725.helpdesk.notification;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import io.github.viveksadhu9725.helpdesk.ticket.TicketAction;

/**
 * Tells people what happened to a ticket. It runs after the commit and on a thread of its own, so it
 * can't undo a change or keep somebody waiting, and a change that is rolled back is never announced.
 *
 * <p>What fails here is logged and lost: the ticket itself still shows what happened.
 */
@Component
class TicketNotificationListener {

	private static final Logger log = LoggerFactory.getLogger(TicketNotificationListener.class);

	private final NotificationWriter notifications;

	private final NotificationMailer mailer;

	TicketNotificationListener(NotificationWriter notifications, NotificationMailer mailer) {
		this.notifications = notifications;
		this.mailer = mailer;
	}

	@Async(NotificationConfig.NOTIFICATION_EXECUTOR)
	@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
	void tellPeople(TicketAction action) {
		List<NotificationEmail> emails;
		try {
			emails = notifications.save(action);
		}
		catch (RuntimeException ex) {
			log.error("Nobody was notified about {}", action, ex);
			return;
		}
		emails.forEach(mailer::send);
	}

}
