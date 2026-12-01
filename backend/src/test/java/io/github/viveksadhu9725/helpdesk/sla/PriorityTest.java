package io.github.viveksadhu9725.helpdesk.sla;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class PriorityTest {

	@ParameterizedTest
	@CsvSource({ "LOW, MEDIUM", "MEDIUM, HIGH", "HIGH, URGENT", "URGENT, URGENT" })
	void oneLevelUpRaisesThePriorityButNeverPastUrgent(Priority priority, Priority expected) {
		assertThat(priority.oneLevelUp()).isEqualTo(expected);
	}

}
