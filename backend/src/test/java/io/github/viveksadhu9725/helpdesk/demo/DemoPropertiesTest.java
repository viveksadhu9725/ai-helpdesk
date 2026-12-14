package io.github.viveksadhu9725.helpdesk.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.PropertySourcesPlaceholdersResolver;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.io.ClassPathResource;

import io.github.viveksadhu9725.helpdesk.user.PasswordPolicy;
import io.github.viveksadhu9725.helpdesk.user.Role;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class DemoPropertiesTest {

	private static final String REAL_ADMIN = "Real-admin-1";

	private final PasswordPolicy policy = new PasswordPolicy();

	@Test
	void threeDifferentPasswordsAreFine() {
		var properties = new DemoProperties("Demo-admin-1", "Demo-agent-1", "Demo-customer-1");

		assertThatCode(() -> properties.check(policy, REAL_ADMIN, false)).doesNotThrowAnyException();
		assertThatCode(() -> properties.check(policy, "", false)).doesNotThrowAnyException();
		assertThatCode(() -> properties.check(policy, null, false)).doesNotThrowAnyException();
	}

	@ParameterizedTest
	@CsvSource(nullValues = "null", value = {
			"'',           Demo-agent-1, Demo-customer-1, DEMO_ADMIN_PASSWORD",
			"null,         Demo-agent-1, Demo-customer-1, DEMO_ADMIN_PASSWORD",
			"Demo-admin-1, short1,       Demo-customer-1, DEMO_AGENT_PASSWORD",
			"Demo-admin-1, Demo-agent-1, no-digit-here,   DEMO_CUSTOMER_PASSWORD" })
	void aMissingOrWeakPasswordIsRefused(String admin, String agent, String customer, String variable) {
		assertThatIllegalStateException()
			.isThrownBy(() -> new DemoProperties(admin, agent, customer).check(policy, REAL_ADMIN, false))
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
			.isThrownBy(() -> new DemoProperties(admin, agent, customer).check(policy, REAL_ADMIN, false))
			.withMessageContaining("different")
			.satisfies(ex -> assertThat(ex.getMessage()).doesNotContain("Demo-", "Real-"));
	}

	/** Otherwise a public demo would start with an admin password that everybody can read in the repository. */
	@Test
	void productionHasNoDefaults() throws IOException {
		assertThat(bind("application-prod.yml", "application.yml")).isEqualTo(new DemoProperties("", "", ""));
	}

	@Test
	void theLocalDefaultsAreAcceptedAndFitTheExamplesInSwaggerUi() throws IOException {
		DemoProperties local = bind("application-dev.yml", "application.yml");
		JsonNode logins;
		try (InputStream file = new ClassPathResource("openapi/examples.json").getInputStream()) {
			logins = JsonMapper.shared().readTree(file).get("POST /api/v1/auth/login").get("request");
		}

		assertThatCode(() -> local.check(policy, REAL_ADMIN, true)).doesNotThrowAnyException();
		assertThat(logins).hasSize(2).allSatisfy(login -> {
			var person = DemoContent.load().people().get(login.get("email").asString().split("@")[0]);
			assertThat(login.get("password").asString())
				.isEqualTo(person.role() == Role.AGENT ? local.agentPassword() : local.customerPassword());
		});
	}

	/** Copied from {@code .env.example}, for example. Those of the agents and customers are public anyway. */
	@Test
	void onlyTheLocalDefaultOfTheAdminIsRefusedElsewhere() throws IOException {
		DemoProperties local = bind("application-dev.yml", "application.yml");

		assertThatIllegalStateException().isThrownBy(() -> local.check(policy, REAL_ADMIN, false))
			.withMessageContaining("DEMO_ADMIN_PASSWORD")
			.satisfies(ex -> assertThat(ex.getMessage()).doesNotContain(local.adminPassword()));
		assertThatCode(() -> new DemoProperties("Own-admin-1", local.agentPassword(), local.customerPassword())
			.check(policy, REAL_ADMIN, false)).doesNotThrowAnyException();
	}

	/**
	 * The commented-out defaults in {@code .env.example} must be the same pair as the dev profile's.
	 *
	 * <p>This is the gap the live demo fell through. The test above already holds
	 * {@code application-dev.yml} and {@code openapi/examples.json} together, but nothing held
	 * {@code .env.example} to either, so somebody reading the repository and somebody reading Swagger
	 * UI could be told two different passwords. Worth pinning because the values are published on
	 * purpose (D64): they are not a secret that may quietly differ per environment, they are an
	 * instruction to a visitor, and an instruction that is wrong anywhere is wrong.
	 */
	@Test
	void theEnvExampleOffersTheSameDefaultsAsTheDevProfile() throws IOException {
		DemoProperties local = bind("application-dev.yml", "application.yml");
		Map<String, String> commentedOut = new LinkedHashMap<>();
		for (String line : Files.readAllLines(Path.of("..", ".env.example"))) {
			String bare = line.strip().replaceFirst("^#", "");
			if (bare.startsWith("DEMO_") && bare.contains("=")) {
				commentedOut.put(bare.substring(0, bare.indexOf('=')), bare.substring(bare.indexOf('=') + 1));
			}
		}

		assertThat(commentedOut).as(".env.example's DEMO_* defaults")
			.containsExactlyInAnyOrderEntriesOf(Map.of("DEMO_ADMIN_PASSWORD", local.adminPassword(),
					"DEMO_AGENT_PASSWORD", local.agentPassword(), "DEMO_CUSTOMER_PASSWORD", local.customerPassword()));
	}

	/** Binds the settings from the given files only (first file wins), without the shell's variables. */
	private static DemoProperties bind(String... files) throws IOException {
		MutablePropertySources sources = new MutablePropertySources();
		for (String file : files) {
			new YamlPropertySourceLoader().load(file, new ClassPathResource(file)).forEach(sources::addLast);
		}
		return new Binder(ConfigurationPropertySources.from(sources), new PropertySourcesPlaceholdersResolver(sources))
			.bind("helpdesk.demo", DemoProperties.class)
			.get();
	}

	@Test
	void passwordsAreNotPrinted() {
		assertThat(new DemoProperties("Demo-admin-1", "Demo-agent-1", "Demo-customer-1").toString())
			.doesNotContain("Demo-admin-1", "Demo-agent-1", "Demo-customer-1");
	}

}
