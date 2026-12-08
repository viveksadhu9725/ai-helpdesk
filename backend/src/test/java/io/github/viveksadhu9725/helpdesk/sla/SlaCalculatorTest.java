package io.github.viveksadhu9725.helpdesk.sla;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;

import org.junit.jupiter.api.Test;

class SlaCalculatorTest {

	private static final Instant DUE = Instant.parse("2026-12-08T10:00:00Z");

	@Test
	void aDeadlineIsMissedFromItsExactMomentOn() {
		assertThat(SlaCalculator.isMissed(DUE, DUE.minusNanos(1000))).isFalse();
		assertThat(SlaCalculator.isMissed(DUE, DUE)).isTrue();
		assertThat(SlaCalculator.isMissed(DUE, DUE.plusSeconds(86_400))).isTrue();
	}

	/** Each deadline on its own: a policy can be stricter about one and more relaxed about the other. */
	@Test
	void theStricterOfTwoDueTimesIsChosenForEachDeadline() {
		SlaDueTimes one = new SlaDueTimes(DUE, DUE.plusSeconds(20));
		SlaDueTimes other = new SlaDueTimes(DUE.plusSeconds(5), DUE.plusSeconds(10));

		SlaDueTimes stricter = new SlaDueTimes(DUE, DUE.plusSeconds(10));
		assertThat(SlaCalculator.stricter(one, other)).isEqualTo(stricter);
		assertThat(SlaCalculator.stricter(other, one)).isEqualTo(stricter);
	}

}
