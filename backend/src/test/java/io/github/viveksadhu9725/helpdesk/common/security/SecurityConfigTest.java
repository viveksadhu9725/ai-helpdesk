package io.github.viveksadhu9725.helpdesk.common.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

import io.github.viveksadhu9725.helpdesk.IntegrationTest;

@IntegrationTest
class SecurityConfigTest {

	@Autowired
	private MockMvcTester mvc;

	@Autowired
	private ApplicationContext context;

	@Test
	void requestsWithoutCredentialsAreNotRejected() {
		// Any path works: until authentication exists, nothing may answer 401 or 403.
		assertThat(mvc.get().uri("/api/v1/does-not-exist")).hasStatus4xxClientError()
			.satisfies(result -> assertThat(result.getResponse().getStatus()).isNotIn(401, 403));
	}

	@Test
	void noDefaultInMemoryUserIsCreated() {
		// Spring Boot logs a generated password when it creates this default user.
		assertThat(context.getBeanProvider(UserDetailsService.class).getIfAvailable()).isNull();
	}

}
