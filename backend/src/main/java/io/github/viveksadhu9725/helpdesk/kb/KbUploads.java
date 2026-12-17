package io.github.viveksadhu9725.helpdesk.kb;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import io.github.viveksadhu9725.helpdesk.common.error.FieldViolation;
import io.github.viveksadhu9725.helpdesk.common.error.RequestValidationException;

/**
 * What the application will accept as a knowledge-base document, checked before a byte is stored.
 *
 * <p>The checks are here rather than as annotations because the interesting one cannot be written as
 * an annotation: a browser's {@code Content-Type} for an upload comes from the file's extension on
 * somebody's laptop, so it is a hint and not evidence. A PDF really begins with {@code %PDF-}, and
 * for a file claiming to be one that is worth looking at - otherwise a renamed spreadsheet is stored,
 * sent to the AI service, refused there, and comes back to the admin as "indexing failed" minutes
 * later instead of as "this is not a PDF" straight away.
 *
 * <p>Every failure is reported the same way the rest of the API reports a bad field: {@code 400
 * VALIDATION_FAILED} with an {@code errors} list naming the part of the form that is wrong.
 */
public final class KbUploads {

	/**
	 * The three kinds of file this application indexes, and what each one is called.
	 *
	 * <p>The same three are a CHECK constraint on {@code kb_documents.content_type} and a check in the
	 * AI service's extraction, so a fourth added here without the other two is refused by the database
	 * rather than stored and then not understood.
	 */
	public static final Map<String, String> ALLOWED_CONTENT_TYPES = Map.of("application/pdf", "PDF",
			"text/plain", "plain text", "text/markdown", "Markdown");

	/**
	 * The largest file accepted, and the same number as
	 * {@code spring.servlet.multipart.max-file-size} in {@code application.yml} and
	 * {@code MAX_UPLOAD_BYTES} in the AI service. Three places check it, each earlier than the last:
	 * the container refuses the request before Spring reads it, this refuses it before anything is
	 * stored, and the AI service refuses it because it should not trust its caller about a file.
	 */
	public static final int MAX_BYTES = 10 * 1024 * 1024;

	/** As long as {@code kb_documents.title}. */
	public static final int MAX_TITLE = 200;

	/** As long as {@code kb_documents.filename}. */
	public static final int MAX_FILENAME = 255;

	/** Every PDF starts with these bytes. */
	static final byte[] PDF_MAGIC = { '%', 'P', 'D', 'F', '-' };

	static final String PDF = "application/pdf";

	private static final Logger log = LoggerFactory.getLogger(KbUploads.class);

	private KbUploads() {
	}

	/**
	 * Checks one upload and hands back the values to store, tidied.
	 *
	 * @param title what the admin called it
	 * @param filename the name the browser sent, which may carry a path
	 * @param declaredContentType the browser's {@code Content-Type} for the file part, possibly with
	 * parameters and possibly in a different case
	 * @param content the file
	 * @throws RequestValidationException naming every part of the form that is wrong, so an admin who
	 * got two things wrong is told both at once
	 */
	public static Checked check(String title, String filename, String declaredContentType, byte[] content) {
		List<FieldViolation> problems = new ArrayList<>();
		String cleanTitle = title == null ? "" : title.strip();
		String cleanFilename = withoutAPath(filename);
		String contentType = normalised(declaredContentType);

		if (cleanTitle.isEmpty()) {
			problems.add(new FieldViolation("title", "A title is required."));
		}
		else if (cleanTitle.length() > MAX_TITLE) {
			problems.add(new FieldViolation("title", "A title can be at most " + MAX_TITLE + " characters."));
		}
		if (cleanFilename.isEmpty()) {
			problems.add(new FieldViolation("file", "The file has no name."));
		}
		else if (cleanFilename.length() > MAX_FILENAME) {
			problems.add(new FieldViolation("file", "The file name can be at most " + MAX_FILENAME + " characters."));
		}
		if (!ALLOWED_CONTENT_TYPES.containsKey(contentType)) {
			problems.add(new FieldViolation("file",
					"Only " + String.join(", ", ALLOWED_CONTENT_TYPES.values()) + " files can be uploaded."));
		}
		if (content == null || content.length == 0) {
			problems.add(new FieldViolation("file", "The file is empty."));
		}
		else if (content.length > MAX_BYTES) {
			problems.add(new FieldViolation("file", "The file can be at most " + MAX_BYTES / (1024 * 1024) + " MB."));
		}
		else if (PDF.equals(contentType) && !looksLikeAPdf(content)) {
			// Checked against the bytes, not the name: the browser said PDF because the file ends in
			// .pdf, and an admin who renamed a Word document would otherwise find out only after the
			// AI service had tried to read it.
			log.info("Refused an upload named {} that claims to be a PDF and does not begin like one", cleanFilename);
			problems.add(new FieldViolation("file", "This file does not look like a PDF inside. "
					+ "Check that the right file was chosen, and that it was not renamed from something else."));
		}
		if (!problems.isEmpty()) {
			throw new RequestValidationException(problems);
		}
		return new Checked(cleanTitle, cleanFilename, contentType, content);
	}

	/**
	 * The content type without its parameters and in lower case, so {@code Text/Markdown;
	 * charset=UTF-8} is recognised as {@code text/markdown}.
	 */
	private static String normalised(String declared) {
		if (declared == null) {
			return "";
		}
		int parameters = declared.indexOf(';');
		String type = parameters < 0 ? declared : declared.substring(0, parameters);
		return type.strip().toLowerCase(Locale.ROOT);
	}

	/**
	 * The name on its own.
	 *
	 * <p>Some browsers send a whole path, and a name that still holds one is both ugly in the list and
	 * the sort of value that becomes a path-traversal bug the first time somebody writes it to a disk.
	 * Nothing here writes files - the bytes go into a column - so this is tidying rather than a fix,
	 * done now because the value outlives the code that happens to use it today. Both separators are
	 * cut, because the path comes from the client's machine and not from this server's.
	 */
	private static String withoutAPath(String filename) {
		if (filename == null) {
			return "";
		}
		String name = filename.strip();
		int lastSeparator = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
		return lastSeparator < 0 ? name : name.substring(lastSeparator + 1).strip();
	}

	private static boolean looksLikeAPdf(byte[] content) {
		if (content.length < PDF_MAGIC.length) {
			return false;
		}
		for (int index = 0; index < PDF_MAGIC.length; index++) {
			if (content[index] != PDF_MAGIC[index]) {
				return false;
			}
		}
		return true;
	}

	/**
	 * An upload that passed every check, with its values tidied.
	 *
	 * @param title trimmed, not empty
	 * @param filename without any path, not empty
	 * @param contentType one of {@link #ALLOWED_CONTENT_TYPES}, lower case, no parameters
	 * @param content not empty, within {@link #MAX_BYTES}, and really a PDF if it says it is
	 */
	public record Checked(String title, String filename, String contentType, byte[] content) {

		/** Not the generated one, which would print the whole file. */
		@Override
		public String toString() {
			return "Checked[title=%s, filename=%s, contentType=%s, content=%d bytes]".formatted(title, filename,
					contentType, content.length);
		}

	}

}
