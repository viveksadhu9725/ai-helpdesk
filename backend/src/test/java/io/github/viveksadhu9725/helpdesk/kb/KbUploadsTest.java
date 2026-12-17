package io.github.viveksadhu9725.helpdesk.kb;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.github.viveksadhu9725.helpdesk.common.error.FieldViolation;
import io.github.viveksadhu9725.helpdesk.common.error.RequestValidationException;

/**
 * What this application will and will not take as a knowledge-base document.
 *
 * <p>No database and no HTTP: these are the rules themselves, and the one that matters most cannot
 * be checked any other way. A browser's {@code Content-Type} for an upload is worked out from the
 * file's extension on somebody's laptop, so a renamed spreadsheet arrives claiming to be a PDF, and
 * only its first bytes say otherwise.
 */
class KbUploadsTest {

	private static final byte[] A_REAL_PDF = "%PDF-1.7\n1 0 obj\n".getBytes(StandardCharsets.UTF_8);

	private static final byte[] SOME_TEXT = "Refunds are paid within 14 days.".getBytes(StandardCharsets.UTF_8);

	@ParameterizedTest
	@CsvSource({ "application/pdf", "text/plain", "text/markdown" })
	void takesTheThreeKindsOfFileTheKnowledgeBaseCanRead(String contentType) {
		byte[] content = "application/pdf".equals(contentType) ? A_REAL_PDF : SOME_TEXT;

		KbUploads.Checked checked = KbUploads.check("Fees and refunds", "fees.md", contentType, content);

		assertThat(checked.contentType()).isEqualTo(contentType);
		assertThat(checked.content()).isEqualTo(content);
	}

	@ParameterizedTest
	@ValueSource(strings = { "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "text/html",
			"image/png", "application/octet-stream", "" })
	void refusesAKindOfFileItCannotRead(String contentType) {
		assertThat(violationsOf(() -> KbUploads.check("Anything", "thing.bin", contentType, SOME_TEXT)))
			.anySatisfy(problem -> {
				assertThat(problem.field()).isEqualTo("file");
				assertThat(problem.message()).contains("PDF", "plain text", "Markdown");
			});
	}

	@Test
	void refusesAFileWhoseTypeTheBrowserDidNotSayAtAll() {
		// MultipartFile.getContentType() is null when the part carried no Content-Type.
		assertThat(violationsOf(() -> KbUploads.check("Anything", "thing.md", null, SOME_TEXT)))
			.extracting(FieldViolation::field)
			.contains("file");
	}

	@ParameterizedTest
	@CsvSource({ "text/markdown; charset=UTF-8, text/markdown", "Text/Markdown, text/markdown",
			"APPLICATION/PDF, application/pdf", "'  text/plain  ', text/plain" })
	void readsATypeTheBrowserWroteInItsOwnWay(String declared, String expected) {
		byte[] content = "application/pdf".equals(expected) ? A_REAL_PDF : SOME_TEXT;

		assertThat(KbUploads.check("Fees", "fees.txt", declared, content).contentType()).isEqualTo(expected);
	}

	@Test
	void refusesAFileThatSaysPdfAndDoesNotBeginLikeOne() {
		// The whole point of looking at the bytes. Without this the file is stored, sent to the AI
		// service, refused there, and comes back to the admin as "indexing failed" minutes later.
		byte[] reallyAWordDocument = { 'P', 'K', 3, 4, 20, 0, 6, 0 };

		assertThat(violationsOf(() -> KbUploads.check("Hostel rules", "hostel.pdf", "application/pdf",
				reallyAWordDocument)))
			.anySatisfy(problem -> {
				assertThat(problem.field()).isEqualTo("file");
				assertThat(problem.message()).contains("does not look like a PDF");
			});
	}

	@Test
	void refusesAFileTooShortToHoldThePdfMarkAtAll() {
		assertThat(violationsOf(() -> KbUploads.check("Hostel rules", "hostel.pdf", "application/pdf",
				"%PD".getBytes(StandardCharsets.UTF_8))))
			.extracting(FieldViolation::field)
			.contains("file");
	}

	@Test
	void doesNotLookForThePdfMarkInAFileThatNeverClaimedToBeOne() {
		// Markdown beginning with a heading is not a PDF and does not pretend to be.
		KbUploads.Checked checked = KbUploads.check("Fees", "fees.md", "text/markdown",
				"# Fees\n".getBytes(StandardCharsets.UTF_8));

		assertThat(checked.filename()).isEqualTo("fees.md");
	}

	@Test
	void refusesAnEmptyFile() {
		assertThat(violationsOf(() -> KbUploads.check("Fees", "fees.md", "text/markdown", new byte[0])))
			.anySatisfy(problem -> assertThat(problem.message()).contains("empty"));
	}

	@Test
	void takesAFileOfExactlyTheLargestSizeAndRefusesOneByteMore() {
		// The limit and the first value past it, together: an off-by-one here is either an admin
		// turned away from a document that fits or a row the database's own CHECK then refuses.
		byte[] exactlyTheLimit = new byte[KbUploads.MAX_BYTES];
		exactlyTheLimit[0] = '%';
		byte[] oneTooMany = new byte[KbUploads.MAX_BYTES + 1];

		assertThat(KbUploads.check("Big", "big.txt", "text/plain", exactlyTheLimit).content())
			.hasSize(KbUploads.MAX_BYTES);
		assertThat(violationsOf(() -> KbUploads.check("Big", "big.txt", "text/plain", oneTooMany)))
			.anySatisfy(problem -> assertThat(problem.message()).contains("10 MB"));
	}

	@ParameterizedTest
	@ValueSource(strings = { "", "   ", "\t\n" })
	void refusesAnEmptyTitle(String title) {
		assertThat(violationsOf(() -> KbUploads.check(title, "fees.md", "text/markdown", SOME_TEXT)))
			.anySatisfy(problem -> {
				assertThat(problem.field()).isEqualTo("title");
				assertThat(problem.message()).contains("required");
			});
	}

	@Test
	void refusesATitleTooLongForTheColumnItWouldBeStoredIn() {
		String tooLong = "x".repeat(KbUploads.MAX_TITLE + 1);

		assertThat(violationsOf(() -> KbUploads.check(tooLong, "fees.md", "text/markdown", SOME_TEXT)))
			.extracting(FieldViolation::field)
			.contains("title");
		assertThat(KbUploads.check("x".repeat(KbUploads.MAX_TITLE), "fees.md", "text/markdown", SOME_TEXT).title())
			.hasSize(KbUploads.MAX_TITLE);
	}

	@Test
	void trimsTheTitleRatherThanStoringTheSpacesSomebodyPasted() {
		assertThat(KbUploads.check("  Fees and refunds  ", "fees.md", "text/markdown", SOME_TEXT).title())
			.isEqualTo("Fees and refunds");
	}

	@ParameterizedTest
	@CsvSource({ "C:\\Users\\vivek\\Documents\\fees.md, fees.md", "/home/vivek/docs/fees.md, fees.md",
			"fees.md, fees.md", "'  fees.md  ', fees.md" })
	void keepsOnlyTheNameWhenABrowserSendsAWholePath(String sent, String stored) {
		assertThat(KbUploads.check("Fees", sent, "text/markdown", SOME_TEXT).filename()).isEqualTo(stored);
	}

	@Test
	void refusesAFileWithNoNameLeftAfterThePathIsCutAway() {
		assertThat(violationsOf(() -> KbUploads.check("Fees", "C:\\Users\\vivek\\", "text/markdown", SOME_TEXT)))
			.anySatisfy(problem -> assertThat(problem.message()).contains("no name"));
	}

	@Test
	void saysEverythingThatIsWrongAtOnceRatherThanOneThingPerTry() {
		// An admin who left the title out and chose the wrong file is told both, because being sent
		// back three times for three fields is the API being unhelpful on purpose.
		RequestValidationException refused = catchThrowableOfType(RequestValidationException.class,
				() -> KbUploads.check("", "notes.docx", "application/msword", new byte[0]));

		assertThat(refused.getErrors()).extracting(FieldViolation::field).contains("title", "file");
		assertThat(refused.getErrors()).hasSizeGreaterThanOrEqualTo(3);
	}

	@Test
	void neverPrintsTheFileItselfWhenAnUploadIsLogged() {
		// A checked upload is handed on through log lines and exception messages, and a 10 MB file
		// rendered as a byte array in a log is both useless and a copy of a document.
		KbUploads.Checked checked = KbUploads.check("Fees", "fees.md", "text/markdown", SOME_TEXT);

		assertThat(checked.toString()).contains("fees.md", SOME_TEXT.length + " bytes").doesNotContain("Refunds");
	}

	/** The fields one call complained about, having first insisted that it complained at all. */
	private static List<FieldViolation> violationsOf(Runnable check) {
		RequestValidationException refused = catchThrowableOfType(RequestValidationException.class, check::run);
		assertThat(refused).as("the upload was accepted").isNotNull();
		return refused.getErrors();
	}

}
