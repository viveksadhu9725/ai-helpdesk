package io.github.viveksadhu9725.helpdesk.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import io.github.viveksadhu9725.helpdesk.user.PasswordPolicy;

class DemoPropertiesTest {

	private static final String REAL_ADMIN = "Real-admin-1";

	private final PasswordPolicy policy = new PasswordPolicy();

	@Test
	void threeDifferentPasswordsAreFine() {
		var properties = new DemoProperties("Demo-admin-1", "Demo-agent-1", "Demo-customer-1");

		assertThatCode(() -> properties.check(policy, REAL_ADMIN)).doesNotThrowAnyException();
		assertThatCode(() -> properties.check(policy, "")).doesNotThrowAnyException();
		assertThatCode(() -> properties.check(policy, null)).doesNotThrowAnyException();
	}

	@ParameterizedTest
	@CsvSource(nullValues = "null", value = {
			"'',           Demo-agent-1, Demo-customer-1, DEMO_ADMIN_PASSWORD",
			"null,         Demo-agent-1, Demo-customer-1, DEMO_ADMIN_PASSWORD",
			"Demo-admin-1, short1,       Demo-customer-1, DEMO_AGENT_PASSWORD",
			"Demo-admin-1, Demo-agent-1, no-digit-here,   DEMO_CUSTOMER_PASSWORD" })
	void aMissingOrWeakPasswordIsRefused(String admin, String agent, String customer, String variable) {
		assertThatIllegalStateException()
			.isThrownBy(() -> new DemoProperties(admin, agent, customer).check(policy, REAL_ADMIN))
			.withMessageContaining(variable)
			.satisfies(ex -> assertThat(ex.getMessage()).doesNotContain("Demo-", "short1", "no-digit-here"));
	}

	/** Those of the agents and customers are published, so whoever reads them must not get further. */
	@ParameterizedTest
	@CsvSource({
			"Real-admin-1, Demo-agent-1, Demo-customer-1",
			"Demo-admin-1, Real-admin-1, Demo-customer-1",
			"Demo-admin-1, Demo-agent-1, Real-admin-1",
			"Demo-admin-1, Demo-admin-1, Demo-customer-1",
			"Demo-admin-1, Demo-agent-1, Demo-admin-1",
			"Demo-admin-1, Demo-agent-1, Demo-agent-1" })
	void aPasswordUsedTwiceIsRefused(String admin, String agent, String customer) {
		assertThatIllegalStateException()
			.isThrownBy(() -> new DemoProperties(admin, agent, customer).check(policy, REAL_ADMIN))
			.withMessageContaining("different")
			.satisfies(ex -> assertThat(ex.getMessage()).doesNotContain("Demo-", "Real-"));
	}

	@Test
	void passwordsAreNotPrinted() {
		assertThat(new DemoProperties("Demo-admin-1", "Demo-agent-1", "Demo-customer-1").toString())
			.doesNotContain("Demo-admin-1", "Demo-agent-1", "Demo-customer-1");
	}

}
