package io.github.viveksadhu9725.helpdesk.kb;

/**
 * Where a knowledge-base document has got to.
 *
 * <p>In the same order as the CHECK constraint on {@code kb_documents.status} (migration V17), and
 * stored by name, so the two lists are read side by side.
 */
public enum KbDocumentStatus {

	/**
	 * Stored, not indexed yet. Also what a document says for ever on a deployment with no AI service
	 * configured - which is the normal state of the public demo, not an edge case. The document is
	 * still worth keeping: switch an AI service on later and a reindex picks it up.
	 */
	PENDING,

	/** Its chunks are in {@code ai.kb_chunks}, and {@code chunk_count} says how many. */
	INDEXED,

	/** Indexing was tried and did not work. {@code error_message} says why, for the admin. */
	FAILED

}
