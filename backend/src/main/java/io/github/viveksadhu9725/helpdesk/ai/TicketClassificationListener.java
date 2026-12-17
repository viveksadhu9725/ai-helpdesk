package io.github.viveksadhu9725.helpdesk.ai;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import io.github.viveksadhu9725.helpdesk.ticket.TicketAction;

/**
 * Asks the AI what a new ticket is about, once the ticket is really there.
 *
 * <p>{@code AFTER_COMMIT}, so a ticket whose creation was rolled back is never classified - and so the
 * background thread cannot look for a row that is not visible to it yet. The work itself is handed to
 * {@link TicketClassifier} on the AI pool: it takes seconds, and the customer pressing "send" should
 * not wait for it.
 *
 * <p>Only for a newly created ticket. That is also what makes a loop impossible: applying a suggestion
 * changes the ticket's category and priority, those changes announce themselves exactly like anybody
 * else's, and this listener hears them - but they are not a creation, so nothing starts a second round.
 * The ticket's own {@code ai_suggestion_status} is a second brake behind this one.
 */
@Component
class TicketClassificationListener {

	private static final Logger log = LoggerFactory.getLogger(TicketClassificationListener.class);

	private final TicketClassifier classifier;

	private final AiClient aiClient;

	TicketClassificationListener(TicketClassifier classifier, AiClient aiClient) {
		this.classifier = classifier;
		this.aiClient = aiClient;
	}

	@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
	void onTicketAction(TicketAction action) {
		if (!action.isCreated() || !aiClient.isEnabled()) {
			// With the AI switched off there is nothing to hand over, so no thread is started and
			// nothing is said about it: a deployment without an AI service behaves as it did before
			// this feature existed, quietly.
			return;
		}
		try {
			classifier.classify(action.ticketId());
		}
		catch (TaskRejectedException ex) {
			// Spring logs it too, but without saying which ticket went unclassified.
			log.error("Ticket {} was not sent to the AI, because the queue is full or the app is stopping",
					action.ticketId(), ex);
		}
	}

}
