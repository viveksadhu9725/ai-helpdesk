package io.github.viveksadhu9725.helpdesk.kb;

/**
 * A document has been stored and is waiting to be indexed.
 *
 * <p>Published inside the transaction that stored it and heard after that transaction commits, which
 * is what makes "the row exists and says PENDING before anything is sent to the AI service" a fact
 * rather than a matter of the order two method calls happen to be written in. The same shape as
 * {@code TicketAction}, for the same reason.
 *
 * @param documentId the document to index
 */
public record KbDocumentStored(long documentId) {
}
