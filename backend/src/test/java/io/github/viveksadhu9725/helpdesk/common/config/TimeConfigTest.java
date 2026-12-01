package io.github.viveksadhu9725.helpdesk.common.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;

class TimeConfigTest {

	@Test
	void clockBeanUsesUtc() {
		Clock clock = new TimeConfig().clock();

		assertThat(clock.getZone()).isEqualTo(ZoneOffset.UTC);
	}

	@Test
	void clockTicksInWholeMicrosecondsLikePostgres() {
		Clock clock = new TimeConfig().clock();

		for (int i = 0; i < 100; i++) {
			assertThat(clock.instant().getNano() % 1_000).isZero();
		}
	}

}
