package io.github.viveksadhu9725.helpdesk.ai.dto;

import java.util.Objects;

/**
 * One document for the AI service to index, as the multipart form it expects.
 *
 * <p>The bytes travel rather than a path or an id to fetch: the AI service has no access to the
 * backend's database and the two may not share a disk, so the one thing both of them can agree on
 * is the file itself.
 *
 * @param documentId the row in {@code kb_documents} these chunks belong to. The AI service writes it
 * as the foreign key of every chunk, so the two halves have to mean the same row
 * @param title what the document is called, for the AI service's own log
 * @param filename the name it was uploaded under
 * @param contentType {@code application/pdf}, {@code text/plain} or {@code text/markdown}, already
 * checked against the file's own first bytes by {@code KbDocumentService}
 * @param content the file, exactly as it was uploaded
 */
public record KbIngestRequest(long documentId, String title, String filename, String contentType, byte[] content) {

	public KbIngestRequest {
		Objects.requireNonNull(title, "title must not be null");
		Objects.requireNonNull(filename, "filename must not be null");
		Objects.requireNonNull(contentType, "contentType must not be null");
		Objects.requireNonNull(content, "content must not be null");
	}

	/**
	 * Deliberately not the record's own: a generated one would print the whole file, so a log line
	 * or an assertion message that happened to include this request would copy a policy document
	 * into it.
	 */
	@Override
	public String toString() {
		return "KbIngestRequest[documentId=%d, filename=%s, contentType=%s, content=%d bytes]"
			.formatted(documentId, filename, contentType, content.length);
	}

}
