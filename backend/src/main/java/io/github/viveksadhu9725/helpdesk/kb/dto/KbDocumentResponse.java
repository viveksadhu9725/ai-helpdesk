package io.github.viveksadhu9725.helpdesk.kb.dto;

import java.time.Instant;

import io.github.viveksadhu9725.helpdesk.kb.KbDocumentStatus;

/**
 * One knowledge-base document, as the API describes it.
 *
 * <p>The file itself is deliberately not here, and there is no endpoint that returns it. Nothing in
 * the product needs to download a policy document back: the admin who uploaded it has it, agents see
 * passages from it as citations on a suggested reply, and an endpoint that served whole documents
 * would be a second place to get the institute's own files wrong.
 *
 * @param id the document
 * @param title what it is called in the list
 * @param filename the name it was uploaded under
 * @param contentType {@code application/pdf}, {@code text/plain} or {@code text/markdown}
 * @param sizeBytes how big the file is
 * @param status PENDING, INDEXED or FAILED
 * @param errorMessage why indexing failed, for the admin. Null unless the status is FAILED
 * @param chunkCount how many searchable pieces it became. Zero unless the status is INDEXED
 * @param createdAt when it was uploaded
 * @param updatedAt when anything about it last changed, which for most documents is when indexing
 * finished
 */
public record KbDocumentResponse(long id, String title, String filename, String contentType, int sizeBytes,
		KbDocumentStatus status, String errorMessage, int chunkCount, Instant createdAt, Instant updatedAt) {
}
