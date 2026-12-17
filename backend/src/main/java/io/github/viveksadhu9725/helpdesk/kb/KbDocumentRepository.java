package io.github.viveksadhu9725.helpdesk.kb;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import io.github.viveksadhu9725.helpdesk.kb.dto.KbDocumentResponse;

/** The knowledge base's documents. */
public interface KbDocumentRepository extends JpaRepository<KbDocument, Long> {

	/**
	 * Every document, newest first, <strong>without its file</strong>.
	 *
	 * <p>Written as a query that builds the response directly rather than loading entities and
	 * mapping them. A document's {@code content} is a basic column, so loading the entity loads the
	 * file with it, and a list of fifty documents would be half a gigabyte of bytes on their way to a
	 * JSON array that does not contain any of them. This is the one query where that matters enough
	 * to be worth not looking like the rest of the application.
	 */
	@Query("""
			select new io.github.viveksadhu9725.helpdesk.kb.dto.KbDocumentResponse(
				d.id, d.title, d.filename, d.contentType, d.sizeBytes, d.status, d.errorMessage,
				d.chunkCount, d.createdAt, d.updatedAt)
			from KbDocument d
			order by d.createdAt desc, d.id desc
			""")
	List<KbDocumentResponse> list();

	/**
	 * The names of the files uploaded so far.
	 *
	 * <p>For the demo seeding, which asks "are these documents here already?" on every start. One
	 * column of a few rows, and not {@link #list()}, because the answer to that question is a set of
	 * names and nothing else.
	 */
	@Query("select d.filename from KbDocument d")
	List<String> filenames();

}
