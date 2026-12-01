package io.github.viveksadhu9725.helpdesk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

@IntegrationTest
class ActuatorHealthTest {

	@Autowired
	private MockMvcTester mvc;

	@Test
	void healthEndpointReportsUp() {
		assertThat(mvc.get().uri("/actuator/health"))
			.hasStatusOk()
			.bodyJson()
			.extractingPath("$.status")
			.isEqualTo("UP");
	}

	@Test
	void healthEndpointHidesComponentDetails() {
		assertThat(mvc.get().uri("/actuator/health"))
			.bodyJson()
			.doesNotHavePath("$.components");
	}

	@Test
	void envEndpointIsNotExposedEvenToSignedInUsers() {
		assertThat(mvc.get().uri("/actuator/env").with(jwt())).hasStatus(HttpStatus.NOT_FOUND);
	}

	@Test
	void otherActuatorPathsNeedAToken() {
		assertThat(mvc.get().uri("/actuator/env")).hasStatus(HttpStatus.UNAUTHORIZED);
	}

}
