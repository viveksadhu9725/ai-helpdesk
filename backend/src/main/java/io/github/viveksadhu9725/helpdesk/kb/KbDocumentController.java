package io.github.viveksadhu9725.helpdesk.kb;

import java.io.IOException;
import java.net.URI;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import io.github.viveksadhu9725.helpdesk.common.error.FieldViolation;
import io.github.viveksadhu9725.helpdesk.common.error.RequestValidationException;
import io.github.viveksadhu9725.helpdesk.common.security.CurrentUser;
import io.github.viveksadhu9725.helpdesk.kb.dto.KbDocumentResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * The knowledge base an admin fills and the AI answers from. Admins only, refused twice: by a URL
 * rule in {@code SecurityConfig} before the upload is read off the socket, and by
 * {@code @PreAuthorize} here.
 *
 * <p>Indexing is not part of any of these requests. An upload answers as soon as the document is
 * stored, with the status {@code PENDING}; the AI service is called afterwards on a pool of its own,
 * and the status says how it went. So an admin never waits on a model, and an AI service that is
 * away or switched off makes no difference to whether a document can be uploaded.
 */
@RestController
@RequestMapping("/api/v1/kb/documents")
@Tag(name = "Knowledge base",
		description = "The policy documents the AI answers from. Admins only. Indexing happens afterwards.")
@ApiResponse(responseCode = "401", description = "Missing, invalid or expired access token (UNAUTHORIZED)",
		content = @Content(mediaType = KbDocumentController.PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "403", description = "Not an admin (FORBIDDEN)",
		content = @Content(mediaType = KbDocumentController.PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
public class KbDocumentController {

	static final String PROBLEM_JSON = MediaType.APPLICATION_PROBLEM_JSON_VALUE;

	private static final Logger log = LoggerFactory.getLogger(KbDocumentController.class);

	private final KbDocumentService documents;

	public KbDocumentController(KbDocumentService documents) {
		this.documents = documents;
	}

	@PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
	@PreAuthorize("hasRole('ADMIN')")
	@Operation(summary = "Upload a document (admin)",
			description = "Stores a PDF, plain text or Markdown file of up to 10 MB and answers at once with the "
					+ "document as `PENDING`. Indexing happens afterwards: poll the document, or the list, for "
					+ "`INDEXED` with a chunk count, or `FAILED` with a reason.\n\n"
					+ "The file's declared type is checked against its first bytes, so a document renamed to .pdf "
					+ "is refused here rather than three minutes later by the AI service.")
	@ApiResponse(responseCode = "201", description = "Stored; Location points to the new document")
	@ApiResponse(responseCode = "400", description = "A missing title, an empty file, a kind of file this "
			+ "application does not index, or a PDF that is not one inside (VALIDATION_FAILED)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "413", description = "The file is larger than 10 MB (UPLOAD_TOO_LARGE)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	public ResponseEntity<KbDocumentResponse> upload(
			@Parameter(description = "The document itself") @RequestPart("file") MultipartFile file,
			@Parameter(description = "What to call it in the list") @RequestParam("title") String title,
			@AuthenticationPrincipal Jwt jwt) {
		KbDocumentResponse stored = documents.upload(CurrentUser.id(jwt),
				KbUploads.check(title, file.getOriginalFilename(), file.getContentType(), bytesOf(file)));
		return ResponseEntity.created(URI.create("/api/v1/kb/documents/" + stored.id())).body(stored);
	}

	@GetMapping
	@PreAuthorize("hasRole('ADMIN')")
	@Operation(summary = "List the documents (admin)",
			description = "Newest first, each with its status and how many chunks it was indexed into. The files "
					+ "themselves are never returned.")
	@ApiResponse(responseCode = "200", description = "The documents")
	public List<KbDocumentResponse> list(@AuthenticationPrincipal Jwt jwt) {
		return documents.list(CurrentUser.id(jwt));
	}

	@GetMapping("/{id}")
	@PreAuthorize("hasRole('ADMIN')")
	@Operation(summary = "Get one document (admin)", description = "Its status, chunk count and, if indexing "
			+ "failed, why. Not the file.")
	@ApiResponse(responseCode = "200", description = "The document")
	@ApiResponse(responseCode = "404", description = "No such document (NOT_FOUND)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	public KbDocumentResponse get(@PathVariable long id, @AuthenticationPrincipal Jwt jwt) {
		return documents.get(CurrentUser.id(jwt), id);
	}

	@DeleteMapping("/{id}")
	@PreAuthorize("hasRole('ADMIN')")
	@Operation(summary = "Delete a document (admin)",
			description = "Removes the document and every chunk of it, so the AI stops answering from it.")
	@ApiResponse(responseCode = "204", description = "Deleted")
	@ApiResponse(responseCode = "404", description = "No such document (NOT_FOUND)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	public ResponseEntity<Void> delete(@PathVariable long id, @AuthenticationPrincipal Jwt jwt) {
		documents.delete(CurrentUser.id(jwt), id);
		return ResponseEntity.noContent().build();
	}

	@PostMapping("/{id}/reindex")
	@PreAuthorize("hasRole('ADMIN')")
	@Operation(summary = "Index a document again (admin)",
			description = "Puts the document back to `PENDING` and sends it to the AI service again. For a "
					+ "document that failed, and for re-embedding a knowledge base after the embedding model "
					+ "changes. Answers at once; the status says how it went.")
	@ApiResponse(responseCode = "200", description = "The document, back to PENDING")
	@ApiResponse(responseCode = "404", description = "No such document (NOT_FOUND)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	public KbDocumentResponse reindex(@PathVariable long id, @AuthenticationPrincipal Jwt jwt) {
		return documents.reindex(CurrentUser.id(jwt), id);
	}

	/**
	 * The uploaded file as bytes.
	 *
	 * <p>Reading a multipart part can fail on its own - a client that stopped sending halfway, a
	 * temporary file the container could not write - and that is a bad request rather than a server
	 * error: nothing of this application's went wrong, and the admin's answer is to upload it again.
	 */
	private static byte[] bytesOf(MultipartFile file) {
		try {
			return file.getBytes();
		}
		catch (IOException ex) {
			log.warn("An uploaded knowledge base document could not be read: {}", ex.toString());
			log.debug("Where the uploaded document could not be read", ex);
			throw new RequestValidationException(
					List.of(new FieldViolation("file", "The file could not be read. Please try uploading it again.")));
		}
	}

}
