package io.github.viveksadhu9725.helpdesk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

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

	/**
	 * Everything an anonymous caller - which is everybody, since the demo address is published - gets
	 * back from health, asserted as the whole body rather than as the absence of the fields I thought
	 * to check. Written by reading the answer: it is not only {@code status}, it also names Spring
	 * Boot's two availability groups. Those are fixed words that say nothing about the machine, so
	 * they are fine; the point is that this test now fails if anything else ever joins them.
	 *
	 * <p>{@code show-details: never} is what keeps the component list out, and the component list is
	 * where the database and the mail host would be named.
	 */
	@Test
	void healthTellsAnAnonymousCallerOnlyTheStatusAndTheProbeNames() throws Exception {
		MvcTestResult result = mvc.get().uri("/actuator/health").exchange();

		assertThat(result).hasStatusOk();
		assertThat(result.getResponse().getContentAsString())
			.isEqualTo("{\"groups\":[\"liveness\",\"readiness\"],\"status\":\"UP\"}");
	}

	/**
	 * The guard asked for by H-021: adding to the exposure list has to break a test rather than
	 * quietly ship. This reads the list Actuator actually built, not the YAML - the discovery page
	 * links every endpoint that is exposed over HTTP, so a new one appears here whether it arrived
	 * through {@code application.yml}, a profile, an environment variable or a dependency.
	 *
	 * <p>{@code health-path} is the templated {@code /actuator/health/{*path}} entry that comes with
	 * health itself, and {@code self} is the page doing the linking; neither is an extra endpoint.
	 */
	@Test
	void onlyHealthAndInfoAreExposedOverHttp() {
		assertThat(mvc.get().uri("/actuator").with(jwt()))
			.hasStatusOk()
			.bodyJson()
			.extractingPath("$._links")
			.asMap()
			.containsOnlyKeys("self", "health", "health-path", "info");
	}

}
