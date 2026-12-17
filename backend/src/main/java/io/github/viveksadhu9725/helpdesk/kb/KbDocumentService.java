package io.github.viveksadhu9725.helpdesk.kb;

import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.viveksadhu9725.helpdesk.common.error.NotFoundException;
import io.github.viveksadhu9725.helpdesk.kb.dto.KbDocumentResponse;
import io.github.viveksadhu9725.helpdesk.user.AdminAccess;
import io.github.viveksadhu9725.helpdesk.user.User;
import io.github.viveksadhu9725.helpdesk.user.UserRepository;

/**
 * The knowledge base's documents: uploading them, listing them, deleting them, and recording what
 * happened when they were indexed.
 *
 * <p>Talking to the AI service is not this class's job - that is {@code ai}'s - and neither is
 * deciding when to try. This stores what was uploaded, says so by publishing
 * {@link KbDocumentStored}, and offers the three writes an indexing round needs:
 * {@link #startIndexing}, {@link #indexed} and {@link #failed}.
 *
 * <p>A round is <strong>three transactions</strong>, exactly as a ticket's classification is:
 *
 * <ol>
 * <li>the document is stored, or put back to {@code PENDING}, and that is committed <em>before</em>
 * anything is sent. A crash mid-call then leaves a document that says it was being indexed, rather
 * than one that looks as though nobody ever tried.</li>
 * <li>the call itself holds no transaction. It can take nearly two minutes.</li>
 * <li>{@link #indexed} or {@link #failed} records the outcome.</li>
 * </ol>
 *
 * <p>Every method here is for admins only, and every one checks in the database that the caller is
 * still an active admin: the access token says so for up to fifteen minutes after it stopped being
 * true.
 */
@Service
public class KbDocumentService {

	static final String NOT_FOUND = "Knowledge base document not found";

	private static final Logger log = LoggerFactory.getLogger(KbDocumentService.class);

	private final KbDocumentRepository documents;

	private final UserRepository users;

	private final AdminAccess adminAccess;

	private final ApplicationEventPublisher events;

	public KbDocumentService(KbDocumentRepository documents, UserRepository users, AdminAccess adminAccess,
			ApplicationEventPublisher events) {
		this.documents = documents;
		this.users = users;
		this.adminAccess = adminAccess;
		this.events = events;
	}

	/**
	 * Stores one uploaded document and asks for it to be indexed.
	 *
	 * <p>The upload has already been checked by {@link KbUploads}, in the controller, so that a file
	 * nobody can use is refused before a 10 MB row is written.
	 *
	 * @param actorId the admin uploading it
	 * @return the document as it now is: {@code PENDING}, with no chunks yet
	 */
	@Transactional
	public KbDocumentResponse upload(long actorId, KbUploads.Checked upload) {
		adminAccess.requireActiveAdmin(actorId);
		// A reference rather than a second lookup. The check above has just loaded this user and
		// proved they are an active admin, and all the insert needs is the id for the foreign key.
		User admin = users.getReferenceById(actorId);
		KbDocument document = documents.save(new KbDocument(upload.title(), upload.filename(), upload.contentType(),
				upload.content(), admin));
		// Heard after this transaction commits, so the row is really there and really says PENDING by
		// the time any thread goes looking for it.
		events.publishEvent(new KbDocumentStored(document.getId()));
		log.info("Admin {} uploaded knowledge base document {} ({}, {} bytes)", actorId, document.getId(),
				document.getFilename(), document.getSizeBytes());
		return KbDocumentMapper.toResponse(document);
	}

	/** Every document, newest first, without its file. */
	@Transactional(readOnly = true)
	public List<KbDocumentResponse> list(long actorId) {
		adminAccess.requireActiveAdmin(actorId);
		return documents.list();
	}

	/**
	 * The names of the files uploaded so far, for a caller deciding whether to upload one.
	 *
	 * @param actorId the admin asking
	 */
	@Transactional(readOnly = true)
	public List<String> filenames(long actorId) {
		adminAccess.requireActiveAdmin(actorId);
		return documents.filenames();
	}

	/** @throws NotFoundException if there is no such document */
	@Transactional(readOnly = true)
	public KbDocumentResponse get(long actorId, long documentId) {
		adminAccess.requireActiveAdmin(actorId);
		return KbDocumentMapper.toResponse(found(documentId));
	}

	/**
	 * Deletes a document, and with it every chunk of it.
	 *
	 * <p>The chunks go because the foreign key from {@code ai.kb_chunks} cascades, in this very
	 * transaction. Nothing calls the AI service to clear them: by the time this has committed they are
	 * already gone, and a second thing doing the same job is a second thing that can disagree.
	 *
	 * @throws NotFoundException if there is no such document
	 */
	@Transactional
	public void delete(long actorId, long documentId) {
		adminAccess.requireActiveAdmin(actorId);
		KbDocument document = found(documentId);
		documents.delete(document);
		log.info("Admin {} deleted knowledge base document {} and its {} chunks", actorId, documentId,
				document.getChunkCount());
	}

	/**
	 * Asks for a document to be indexed again.
	 *
	 * <p>Allowed whatever state it is in. A document that failed is the obvious case; one that is
	 * already indexed is the useful one, because that is how a knowledge base gets re-embedded after
	 * the embedding model changes.
	 *
	 * @throws NotFoundException if there is no such document
	 */
	@Transactional
	public KbDocumentResponse reindex(long actorId, long documentId) {
		adminAccess.requireActiveAdmin(actorId);
		KbDocument document = found(documentId);
		document.startIndexing();
		documents.save(document);
		events.publishEvent(new KbDocumentStored(documentId));
		log.info("Admin {} asked for knowledge base document {} to be indexed again", actorId, documentId);
		return KbDocumentMapper.toResponse(document);
	}

	/**
	 * Marks a document as being indexed and hands back the file to send, or nothing if there is
	 * nothing to send.
	 *
	 * <p>A transaction of its own, committed before the caller makes its call. The only reason there
	 * is nothing to send is that the document was deleted between the commit that stored it and this
	 * thread getting to run, which is normal rather than an error.
	 */
	@Transactional
	public Optional<KbDocumentContent> startIndexing(long documentId) {
		KbDocument document = documents.findById(documentId).orElse(null);
		if (document == null) {
			log.debug("Document {} was gone before it could be indexed", documentId);
			return Optional.empty();
		}
		document.startIndexing();
		// Written and committed before the caller's call goes out, which is the point of this being a
		// transaction of its own.
		documents.saveAndFlush(document);
		return Optional.of(new KbDocumentContent(document.getTitle(), document.getFilename(),
				document.getContentType(), document.getContent()));
	}

	/** Records that a document was indexed into this many chunks. */
	@Transactional
	public void indexed(long documentId, int chunks) {
		documents.findById(documentId).ifPresentOrElse(document -> {
			document.indexed(chunks);
			documents.save(document);
			log.info("Knowledge base document {} was indexed as {} chunks", documentId, chunks);
		}, () -> log.debug("Document {} was gone before its chunk count could be stored", documentId));
	}

	/**
	 * Records that indexing a document did not work.
	 *
	 * @param reason a sentence for the admin who uploaded it. Never a stack trace and never the AI
	 * service's address
	 */
	@Transactional
	public void failed(long documentId, String reason) {
		documents.findById(documentId).ifPresentOrElse(document -> {
			document.failed(reason);
			documents.save(document);
			log.warn("Knowledge base document {} could not be indexed: {}", documentId, reason);
		}, () -> log.debug("Document {} was gone before its failure could be stored", documentId));
	}

	private KbDocument found(long documentId) {
		return documents.findById(documentId).orElseThrow(() -> new NotFoundException(NOT_FOUND));
	}

	/**
	 * What the AI service needs to index one document.
	 *
	 * @param title what it is called
	 * @param filename the name it was uploaded under
	 * @param contentType one of the three kinds that can be read
	 * @param content the file itself
	 */
	public record KbDocumentContent(String title, String filename, String contentType, byte[] content) {

		/** Not the generated one, which would print the whole file. */
		@Override
		public String toString() {
			return "KbDocumentContent[title=%s, filename=%s, contentType=%s, content=%d bytes]".formatted(title,
					filename, contentType, content.length);
		}

	}

}
