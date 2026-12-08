package io.github.viveksadhu9725.helpdesk;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import io.github.viveksadhu9725.helpdesk.common.config.RequiredSettings;

@IntegrationTest
class HelpdeskApplicationTests {

	@Test
	void contextLoads() {
	}

	/**
	 * A real start must refuse a missing setting. The check only works when it is registered, and
	 * nothing else would notice if that line disappeared.
	 */
	@Test
	void everyRealStartChecksTheRequiredSettings() {
		assertThat(HelpdeskApplication.application().getListeners()).hasAtLeastOneElementOfType(RequiredSettings.class);
	}

}
