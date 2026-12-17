package io.github.viveksadhu9725.helpdesk.ai;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import io.github.viveksadhu9725.helpdesk.kb.KbDocumentStored;

/**
 * Sends a stored knowledge-base document to be indexed, once it is really there.
 *
 * <p>{@code AFTER_COMMIT}, so an upload that was rolled back is never sent, and so the background
 * thread cannot go looking for a row it cannot see yet. The same shape as
 * {@code TicketClassificationListener}, for the same reasons.
 */
@Component
class KbIndexingListener {

	private static final Logger log = LoggerFactory.getLogger(KbIndexingListener.class);

	private final KbIndexer indexer;

	private final AiClient aiClient;

	KbIndexingListener(KbIndexer indexer, AiClient aiClient) {
		this.indexer = indexer;
		this.aiClient = aiClient;
	}

	@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
	void onDocumentStored(KbDocumentStored stored) {
		if (!aiClient.isEnabled()) {
			// The document stays PENDING. That is the whole behaviour of a deployment without an AI
			// service, and it is quiet on purpose: nothing failed.
			return;
		}
		try {
			indexer.index(stored.documentId());
		}
		catch (TaskRejectedException ex) {
			// Spring logs it too, but without saying which document went unindexed.
			log.error("Knowledge base document {} was not sent to the AI, because the queue is full or the app "
					+ "is stopping", stored.documentId(), ex);
		}
	}

}
