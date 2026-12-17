package io.github.viveksadhu9725.helpdesk.ai.dto;

/**
 * What {@code POST /v1/kb/documents} answers: how many chunks the document became.
 *
 * <p>The number is stored on the document, so an admin can see that a document is not only indexed
 * but indexed into something: a one-chunk handbook means the text was not where it was expected.
 *
 * @param chunks never negative. A document that produced none would have been refused by the AI
 * service as unreadable rather than answered with zero
 */
public record KbIngestResult(int chunks) {

	public KbIngestResult {
		if (chunks < 0) {
			throw new IllegalArgumentException("the AI service answered with a negative number of chunks");
		}
	}

}
