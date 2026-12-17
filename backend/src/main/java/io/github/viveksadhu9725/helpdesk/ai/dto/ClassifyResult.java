package io.github.viveksadhu9725.helpdesk.ai.dto;

import java.math.BigDecimal;
import java.math.RoundingMode;

import io.github.viveksadhu9725.helpdesk.sla.Priority;

/**
 * What {@code POST /v1/classify} answers: the AI service's checked view of what the model said.
 *
 * <p>It checks the model's answer on its side - a category it was never offered becomes null, a
 * confidence off the scale is brought back - and this record checks it again here. That is not
 * distrust of the other service so much as the rule that a value crossing a network is input: the
 * fields are read by Jackson from whatever arrived at the socket, and the only thing that makes them
 * true is this constructor.
 *
 * <p>Anything it refuses comes out of {@code AiClient} as {@code AiUnavailableException}, because
 * Jackson cannot build the record and the answer is therefore one the backend could not read. The
 * ticket is then marked {@code FAILED}, which is the right outcome: no suggestion was made.
 *
 * @param categoryId one of the ids that were sent, or null when no category fits
 * @param priority never null
 * @param confidence 0 to 1, rounded to the three decimal places the column holds
 * @param reasoning why, for the agent who sees the suggestion. Not stored today; the UI shows it in
 * H-034, and it is already here so that the API does not have to change for it
 */
public record ClassifyResult(Long categoryId, Priority priority, BigDecimal confidence, String reasoning) {

	/** As many decimal places as {@code tickets.ai_confidence} holds. */
	private static final int CONFIDENCE_SCALE = 3;

	/** As much of the explanation as is worth keeping, matching the AI service's own limit. */
	private static final int MAX_REASONING = 500;

	/** Says the sentence was cut, rather than letting it look like the AI stopped mid-word. */
	private static final String CUT = "...";

	public ClassifyResult {
		if (priority == null) {
			throw new IllegalArgumentException("the AI service answered without a priority");
		}
		if (confidence == null) {
			// Not defaulted: this number decides whether a suggestion is put on somebody's ticket
			// without anybody looking at it, and there is no honest value to invent for it.
			throw new IllegalArgumentException("the AI service answered without a confidence");
		}
		confidence = confidence.max(BigDecimal.ZERO).min(BigDecimal.ONE).setScale(CONFIDENCE_SCALE,
				RoundingMode.HALF_UP);
		reasoning = shortened(reasoning);
	}

	private static String shortened(String reasoning) {
		if (reasoning == null) {
			// Never null out of here: the rest of the application should not have to ask whether the AI
			// service left the field out or sent an empty one, because nothing turns on the difference.
			return "";
		}
		String stripped = reasoning.strip();
		return stripped.length() <= MAX_REASONING ? stripped
				: stripped.substring(0, MAX_REASONING - CUT.length()) + CUT;
	}

}
