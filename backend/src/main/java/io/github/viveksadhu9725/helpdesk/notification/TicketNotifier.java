package io.github.viveksadhu9725.helpdesk.notification;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

import io.github.viveksadhu9725.helpdesk.ticket.TicketAction;

/**
 * Tells people what happened to a ticket, on a thread of its own: it can't undo the change or keep
 * somebody waiting.
 *
 * <p>What fails here is logged and lost: the ticket itself still shows what happened.
 */
@Component
class TicketNotifier {

	private static final Logger log = LoggerFactory.getLogger(TicketNotifier.class);

	private final NotificationWriter notifications;

	private final NotificationMailer mailer;

	TicketNotifier(NotificationWriter notifications, NotificationMailer mailer) {
		this.notifications = notifications;
		this.mailer = mailer;
	}

	@Async(NotificationConfig.NOTIFICATION_EXECUTOR)
	void tellPeople(TicketAction action) {
		List<NotificationEmail> emails;
		try {
			emails = notifications.save(action);
		}
		catch (RuntimeException | Error ex) {
			log.error("Nobody was notified about {}", action, ex);
			return;
		}
		emails.forEach(mailer::send);
	}

}
