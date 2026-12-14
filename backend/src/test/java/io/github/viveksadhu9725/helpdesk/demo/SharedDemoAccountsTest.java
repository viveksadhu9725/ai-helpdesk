package io.github.viveksadhu9725.helpdesk.demo;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.annotation.Transactional;

import io.github.viveksadhu9725.helpdesk.TestcontainersConfiguration;
import io.github.viveksadhu9725.helpdesk.user.SharedAccounts;
import tools.jackson.databind.json.JsonMapper;

/**
 * The demo accounts are shared: their passwords are published next to the live address, so anybody
 * can sign in with them. That is the point of them, and it is also the danger - one visitor changing
 * one password would lock every other visitor out until somebody reset the data.
 *
 * <p>So the seeded accounts cannot change their password at all. An account a visitor made for
 * themselves still can, which is the way out the refusal points at.
 *
 * <p>The annotations are exactly those of {@link DemoDataSeederTest}, so this shares its context and
 * its already-seeded database instead of starting a second one.
 */
@SpringBootTest(properties = { "helpdesk.admin.email=owner@example.com", "helpdesk.admin.password=Real-owner-1",
		"helpdesk.demo.admin-password=Test-admin-1", "helpdesk.demo.agent-password=Test-agent-1",
		"helpdesk.demo.customer-password=Test-customer-1" })
@AutoConfigureMockMvc
@ActiveProfiles({ "test", "demo" })
@Import(TestcontainersConfiguration.class)
class SharedDemoAccountsTest {

	private static final String DEMO_CUSTOMER = "aarav.mehta@northbridge.example";

	private static final String DEMO_CUSTOMER_PASSWORD = "Test-customer-1";

	private static final String DEMO_AGENT = "kavita.iyer@northbridge.example";

	private static final String DEMO_AGENT_PASSWORD = "Test-agent-1";

	private static final String NEW_PASSWORD = "A-visitor-chose-this-1";

	@Autowired
	private MockMvcTester mvc;

	@Autowired
	private JsonMapper json;

	@Autowired
	private SharedAccounts sharedAccounts;

	@Test
	void theSeededCustomerCannotChangeTheSharedPassword() {
		MvcTestResult result = changePassword(DEMO_CUSTOMER, DEMO_CUSTOMER_PASSWORD);

		assertThat(result).hasStatus(HttpStatus.FORBIDDEN);
		assertThat(result).bodyJson().extractingPath("$.code").isEqualTo("FORBIDDEN");
		assertThat(result).bodyJson().extractingPath("$.detail").asString().contains("shared demo account");
	}

	@Test
	void theSeededAgentCannotEither() {
		assertThat(changePassword(DEMO_AGENT, DEMO_AGENT_PASSWORD)).hasStatus(HttpStatus.FORBIDDEN);
	}

	/** The refusal is worth nothing if the password changed anyway. */
	@Test
	void theSharedPasswordStillWorksAfterTheAttempt() {
		changePassword(DEMO_CUSTOMER, DEMO_CUSTOMER_PASSWORD);

		assertThat(login(DEMO_CUSTOMER, DEMO_CUSTOMER_PASSWORD)).hasStatusOk();
		assertThat(login(DEMO_CUSTOMER, NEW_PASSWORD)).hasStatus(HttpStatus.UNAUTHORIZED);
	}

	/**
	 * What the refusal tells a visitor to do instead has to work.
	 *
	 * <p>Rolled back, because this context's database is the seeded demo and
	 * {@code DemoDataSeederTest} counts the people in it.
	 */
	@Test
	@Transactional
	void anAccountAVisitorMadeThemselvesCanChangeItsPassword() {
		String email = "visitor-" + UUID.randomUUID() + "@visitor.example";
		String password = "First-password-1";
		MvcTestResult registered = mvc.post()
			.uri("/api/v1/auth/register")
			.contentType(MediaType.APPLICATION_JSON)
			.content(body(Map.of("email", email, "password", password, "fullName", "A Visitor")))
			.exchange();
		assertThat(registered).hasStatus(HttpStatus.CREATED);

		assertThat(changePassword(email, password)).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(login(email, NEW_PASSWORD)).hasStatusOk();
	}

	@Test
	void everySeededAccountCountsAsShared() {
		assertThat(sharedAccounts.isShared(DEMO_CUSTOMER)).isTrue();
		assertThat(sharedAccounts.isShared(DEMO_AGENT)).isTrue();
		assertThat(sharedAccounts.isShared("meenakshi.raghavan@northbridge.example")).isTrue();
		assertThat(sharedAccounts.isShared("owner@example.com")).isFalse();
		assertThat(sharedAccounts.isShared("somebody@northbridge.example")).isFalse();
	}

	private MvcTestResult changePassword(String email, String currentPassword) {
		MvcTestResult login = login(email, currentPassword);
		assertThat(login).hasStatusOk();
		String token = json.readTree(login.getResponse().getContentAsByteArray()).at("/accessToken").asString();
		return mvc.post()
			.uri("/api/v1/auth/change-password")
			.header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
			.contentType(MediaType.APPLICATION_JSON)
			.content(body(Map.of("currentPassword", currentPassword, "newPassword", NEW_PASSWORD)))
			.exchange();
	}

	private MvcTestResult login(String email, String password) {
		return mvc.post()
			.uri("/api/v1/auth/login")
			.contentType(MediaType.APPLICATION_JSON)
			.content(body(Map.of("email", email, "password", password)))
			.exchange();
	}

	private String body(Map<String, String> fields) {
		return json.writeValueAsString(fields);
	}

}
