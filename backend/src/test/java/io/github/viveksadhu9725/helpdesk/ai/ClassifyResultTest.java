package io.github.viveksadhu9725.helpdesk.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;

import io.github.viveksadhu9725.helpdesk.ai.dto.ClassifyResult;
import io.github.viveksadhu9725.helpdesk.sla.Priority;

/**
 * The second check on what comes back over the wire. The AI service checks the model's answer and is
 * the one that should; this checks the AI service, because the column it ends up in is
 * {@code numeric(4,3)} with a range the database will enforce whether or not anybody asked it to - and
 * a constraint violation at that point costs a whole classification for a value that could be rounded.
 */
class ClassifyResultTest {

	@ParameterizedTest
	@CsvSource({ "0.9123456, 0.912", "1.7, 1.000", "-0.2, 0.000", "1, 1.000", "0, 0.000" })
	void aConfidenceIsBroughtIntoTheRangeAndTheScaleTheColumnAllows(String given, String stored) {
		assertThat(result(given).confidence()).isEqualTo(new BigDecimal(stored));
	}

	@Test
	void aReasoningTooLongForAnybodyToReadIsCutShort() {
		String essay = "x".repeat(900);

		assertThat(result("0.5", essay).reasoning()).hasSize(500).endsWith("...");
	}

	@Test
	void surroundingWhitespaceGoesAndNothingAtAllBecomesNothing() {
		assertThat(result("0.5", "  it is about billing  ").reasoning()).isEqualTo("it is about billing");
		// Never null, so nothing downstream has to tell a missing field from an empty one.
		assertThat(result("0.5", "   ").reasoning()).isEmpty();
		assertThat(result("0.5", null).reasoning()).isEmpty();
	}

	@Test
	void noCategoryIsAFineAnswer() {
		assertThat(new ClassifyResult(null, Priority.LOW, new BigDecimal("0.2"), "Nothing fits.").categoryId()).isNull();
	}

	/**
	 * Refused rather than defaulted: a missing priority or confidence means the answer did not come
	 * from the AI service as it is written, and guessing a MEDIUM here would put a value on a ticket
	 * that nothing stands behind. The exception becomes a failed classification, which is the truth.
	 */
	@ParameterizedTest
	@NullSource
	void anAnswerWithoutAPriorityIsRefused(Priority missing) {
		assertThatIllegalArgumentException()
			.isThrownBy(() -> new ClassifyResult(1L, missing, new BigDecimal("0.9"), "Billing."));
	}

	@ParameterizedTest
	@NullSource
	void anAnswerWithoutAConfidenceIsRefused(BigDecimal missing) {
		assertThatIllegalArgumentException()
			.isThrownBy(() -> new ClassifyResult(1L, Priority.HIGH, missing, "Billing."));
	}

	private static ClassifyResult result(String confidence) {
		return result(confidence, "Billing.");
	}

	private static ClassifyResult result(String confidence, String reasoning) {
		return new ClassifyResult(1L, Priority.HIGH, new BigDecimal(confidence), reasoning);
	}

}
