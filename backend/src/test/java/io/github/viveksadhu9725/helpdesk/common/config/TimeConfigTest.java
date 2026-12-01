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

}
