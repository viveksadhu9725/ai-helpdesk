package io.github.viveksadhu9725.helpdesk.kb;

import io.github.viveksadhu9725.helpdesk.kb.dto.KbDocumentResponse;

/** Turns a stored document into what the API answers with. */
final class KbDocumentMapper {

	private KbDocumentMapper() {
	}

	static KbDocumentResponse toResponse(KbDocument document) {
		return new KbDocumentResponse(document.getId(), document.getTitle(), document.getFilename(),
				document.getContentType(), document.getSizeBytes(), document.getStatus(), document.getErrorMessage(),
				document.getChunkCount(), document.getCreatedAt(), document.getUpdatedAt());
	}

}
