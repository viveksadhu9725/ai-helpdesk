package io.github.viveksadhu9725.helpdesk.kb;

import java.util.Objects;

import io.github.viveksadhu9725.helpdesk.common.persistence.AuditedEntity;
import io.github.viveksadhu9725.helpdesk.user.User;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

/**
 * One document of the knowledge base: a policy an admin uploaded, the file itself, and whether it
 * has been indexed.
 *
 * <p>The file lives in the database rather than on a disk. The application is one process on a
 * platform with no persistent disk, so a file written beside it would not survive a deploy; and
 * keeping the bytes next to the status means a reindex re-reads exactly what was uploaded rather
 * than whatever is at a path by then. The cost is a row that can be 10 MB, which is why the only
 * query that returns a list of documents is written to leave {@link #content} out of it (see
 * {@link KbDocumentRepository#list()}).
 *
 * <p>The chunks are not mapped here. They belong to the AI service, in the {@code ai} schema, and
 * the only thing this side keeps about them is how many there are. Deleting a document deletes them,
 * because the foreign key cascades in the database.
 */
@Entity
@Table(name = "kb_documents")
public class KbDocument extends AuditedEntity {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(nullable = false, length = 200)
	private String title;

	@Column(nullable = false, length = 255)
	private String filename;

	@Column(name = "content_type", nullable = false, length = 100)
	private String contentType;

	@Column(name = "size_bytes", nullable = false)
	private int sizeBytes;

	/**
	 * Plain {@code byte[]}, which Hibernate maps to PostgreSQL's {@code bytea}. Deliberately not
	 * {@code @Lob}: that would store it as a large object with an OID of its own, which needs its own
	 * cleanup and is not what V17 creates.
	 */
	@Column(nullable = false)
	private byte[] content;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 20)
	private KbDocumentStatus status = KbDocumentStatus.PENDING;

	@Column(name = "error_message")
	private String errorMessage;

	@Column(name = "chunk_count", nullable = false)
	private int chunkCount;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "uploaded_by", nullable = false, updatable = false)
	private User uploadedBy;

	/** For JPA only. */
	protected KbDocument() {
	}

	/**
	 * A document as it is first stored: {@code PENDING}, with no chunks.
	 *
	 * <p>Everything is expected to have been checked already - the type, the size, the magic bytes,
	 * the trimmed title - by {@link KbDocumentService}, which is where the admin gets a sentence
	 * naming the field that is wrong rather than a constraint violation.
	 */
	public KbDocument(String title, String filename, String contentType, byte[] content, User uploadedBy) {
		this.title = Objects.requireNonNull(title, "title must not be null");
		this.filename = Objects.requireNonNull(filename, "filename must not be null");
		this.contentType = Objects.requireNonNull(contentType, "contentType must not be null");
		this.content = Objects.requireNonNull(content, "content must not be null").clone();
		this.sizeBytes = content.length;
		this.uploadedBy = Objects.requireNonNull(uploadedBy, "uploadedBy must not be null");
	}

	/**
	 * Puts the document back to {@code PENDING}, ready for an indexing round.
	 *
	 * <p>Allowed from any status, unlike a ticket's classification: a reindex is something an admin
	 * asks for on purpose, including for a document that failed last time or is already indexed. What
	 * it clears is the previous outcome, so a document being indexed again does not keep showing the
	 * chunk count or the error message of the round before - which would otherwise read as the result
	 * of the round that is still running.
	 *
	 * <p>Nothing stops two rounds at once, and nothing needs to: the AI service replaces a document's
	 * chunks in one transaction, so the later of two answers simply wins and neither can leave half a
	 * document indexed.
	 */
	public void startIndexing() {
		this.status = KbDocumentStatus.PENDING;
		this.chunkCount = 0;
		this.errorMessage = null;
	}

	/** Records a finished indexing round. */
	public void indexed(int chunks) {
		if (chunks < 0) {
			throw new IllegalArgumentException("a document cannot have a negative number of chunks");
		}
		this.status = KbDocumentStatus.INDEXED;
		this.chunkCount = chunks;
		this.errorMessage = null;
	}

	/**
	 * Records that indexing did not work, with a sentence for the admin who uploaded it.
	 *
	 * @param reason never blank; the database refuses a {@code FAILED} document without one, because
	 * a failure nobody can act on is a dead end
	 */
	public void failed(String reason) {
		if (reason == null || reason.isBlank()) {
			throw new IllegalArgumentException("a document that failed has to say why");
		}
		this.status = KbDocumentStatus.FAILED;
		this.chunkCount = 0;
		this.errorMessage = reason;
	}

	public Long getId() {
		return id;
	}

	public String getTitle() {
		return title;
	}

	public String getFilename() {
		return filename;
	}

	public String getContentType() {
		return contentType;
	}

	public int getSizeBytes() {
		return sizeBytes;
	}

	/** A copy, so nothing outside can change the bytes that were uploaded. */
	public byte[] getContent() {
		return content.clone();
	}

	public KbDocumentStatus getStatus() {
		return status;
	}

	public String getErrorMessage() {
		return errorMessage;
	}

	public int getChunkCount() {
		return chunkCount;
	}

	public User getUploadedBy() {
		return uploadedBy;
	}

}
