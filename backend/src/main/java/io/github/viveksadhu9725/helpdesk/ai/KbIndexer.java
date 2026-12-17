package io.github.viveksadhu9725.helpdesk.ai;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

import io.github.viveksadhu9725.helpdesk.ai.dto.KbIngestRequest;
import io.github.viveksadhu9725.helpdesk.ai.dto.KbIngestResult;
import io.github.viveksadhu9725.helpdesk.kb.KbDocumentService;
import io.github.viveksadhu9725.helpdesk.kb.KbDocumentService.KbDocumentContent;

/**
 * Has one knowledge-base document indexed by the AI service, on a thread of its own.
 *
 * <p>Three steps, and the middle one is deliberately outside any transaction:
 *
 * <ol>
 * <li>mark the document {@code PENDING} and commit that, which also hands back the file to send;</li>
 * <li>send it, which can take up to {@link AiClient#KB_INGEST_READ_TIMEOUT};</li>
 * <li>write how many chunks it became, or why it did not work.</li>
 * </ol>
 *
 * <p>Nothing that happens here may reach the admin who uploaded the document. Their upload was stored
 * and answered before this thread started; a document that cannot be indexed is a document in the
 * list with a reason beside it, which is exactly what the status column is for.
 *
 * <p>Two kinds of failure are worth telling apart, and the AI service's own {@code code} is what tells
 * them apart. A document it refused - a scanned PDF with no text in it, a file holding more text than
 * it indexes - is the admin's to do something about, so the sentence they are shown says what. A
 * service that is down or too slow is nobody's fault and the document simply says so; reindexing it
 * later is the whole of the remedy.
 */
@Component
public class KbIndexer {

	/**
	 * Shown on a document the AI service refused for a reason of its own. One sentence per code,
	 * written here rather than taken from the other service's body: a message the client sees should
	 * be one this application controls.
	 */
	static final String UNREADABLE = "No text could be read from this file. A PDF made by scanning paper "
			+ "holds pictures rather than text and has to be run through OCR first.";

	static final String TOO_MUCH_TEXT = "This document holds more text than the knowledge base indexes from one "
			+ "file. Split it into sections and upload those.";

	static final String WRONG_KIND = "The knowledge base cannot read this kind of file.";

	/** Shown when the AI service was simply not there, or was too slow. */
	static final String NOT_INDEXED_YET = "The AI service could not index this document. Try again from the "
			+ "knowledge base page.";

	private static final Logger log = LoggerFactory.getLogger(KbIndexer.class);

	private final AiClient aiClient;

	private final KbDocumentService documents;

	public KbIndexer(AiClient aiClient, KbDocumentService documents) {
		this.aiClient = aiClient;
		this.documents = documents;
	}

	/**
	 * Indexes one document, if there is any point in trying. Never throws: the caller is an event
	 * listener on a background thread and there is nobody left to tell.
	 *
	 * @param documentId the document that was just stored, or that an admin asked to reindex
	 */
	@Async(AiConfig.KB_EXECUTOR)
	public void index(long documentId) {
		if (!aiClient.isEnabled()) {
			// Asked again here, and not only by the listener: this method is public, and with the AI
			// off a call would otherwise mark the document PENDING and then throw. PENDING is where a
			// document rests on a deployment with no AI service, which is the normal state of the
			// public demo, so nothing is logged about it either.
			return;
		}
		try {
			KbDocumentContent document = documents.startIndexing(documentId).orElse(null);
			if (document == null) {
				return;
			}
			KbIngestResult indexed = aiClient.indexDocument(new KbIngestRequest(documentId, document.title(),
					document.filename(), document.contentType(), document.content()));
			documents.indexed(documentId, indexed.chunks());
		}
		catch (AiUnavailableException ex) {
			// One WARN naming the document, and never a word of what is in it. AiClient has already
			// logged what actually went wrong.
			log.warn("The AI service could not index document {}: {}", documentId, ex.getMessage());
			documents.failed(documentId, reasonFor(ex));
		}
		catch (RuntimeException | Error ex) {
			// A bug here must not disappear into a background thread. The document keeps whatever it
			// last said, which is PENDING: honest, because the AI was asked and nothing came of it.
			log.error("Indexing knowledge base document {} failed", documentId, ex);
		}
	}

	/**
	 * What to show the admin, from the AI service's own code for the refusal.
	 *
	 * <p>An unknown code - one a newer AI service invented - reads as "not indexed yet" rather than as
	 * something about the file, because the one thing this side can be sure of is that it does not
	 * know.
	 */
	private static String reasonFor(AiUnavailableException ex) {
		String code = ex.serviceCode();
		if (code == null) {
			return NOT_INDEXED_YET;
		}
		return switch (code) {
			case "DOCUMENT_UNREADABLE" -> UNREADABLE;
			case "DOCUMENT_TOO_LARGE", "UPLOAD_TOO_LARGE" -> TOO_MUCH_TEXT;
			case "UNSUPPORTED_CONTENT_TYPE" -> WRONG_KIND;
			default -> NOT_INDEXED_YET;
		};
	}

}
