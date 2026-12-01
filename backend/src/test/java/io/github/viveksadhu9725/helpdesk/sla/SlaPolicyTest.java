package io.github.viveksadhu9725.helpdesk.sla;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;

import org.junit.jupiter.api.Test;

class SlaPolicyTest {

	@Test
	void dueTimesAddThePolicyMinutesToTheStart() {
		SlaPolicy policy = new SlaPolicy(Priority.HIGH, 120, 1440);
		Instant created = Instant.parse("2026-03-01T22:15:00Z");

		SlaDueTimes due = policy.dueTimes(created);

		assertThat(due.firstResponseDueAt()).isEqualTo(Instant.parse("2026-03-02T00:15:00Z"));
		assertThat(due.resolutionDueAt()).isEqualTo(Instant.parse("2026-03-02T22:15:00Z"));
	}

	@Test
	void dueTimesUseWallClockTimeAcrossAMonthEnd() {
		SlaPolicy policy = new SlaPolicy(Priority.LOW, 1440, 7200);

		SlaDueTimes due = policy.dueTimes(Instant.parse("2026-02-27T10:00:00Z"));

		assertThat(due.firstResponseDueAt()).isEqualTo(Instant.parse("2026-02-28T10:00:00Z"));
		assertThat(due.resolutionDueAt()).isEqualTo(Instant.parse("2026-03-04T10:00:00Z"));
	}

}
