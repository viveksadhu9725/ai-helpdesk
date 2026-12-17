package io.github.viveksadhu9725.helpdesk.common.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.event.ApplicationPreparedEvent;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.mock.env.MockEnvironment;

class RequiredSettingsTest {

	private static final String SECRET = "aGVscGRlc2stdGVzdC1vbmx5LXNpZ25pbmcta2V5LTAxMjM0NTY3ODktbmV2ZXI=";

	@Test
	void acceptsADevelopmentStartWithTheSigningKeyAlone() {
		MockEnvironment environment = new MockEnvironment().withProperty("helpdesk.jwt.secret", SECRET);
		environment.setActiveProfiles("dev");

		assertThatCode(() -> RequiredSettings.check(environment)).doesNotThrowAnyException();
	}

	@Test
	void acceptsADeploymentWithEveryDatabaseSettingAndTheSigningKey() {
		assertThatCode(() -> RequiredSettings.check(prod())).doesNotThrowAnyException();
	}

	@Test
	void refusesToStartWithoutTheSigningKey() {
		MockEnvironment environment = new MockEnvironment();
		environment.setActiveProfiles("dev");

		assertThatExceptionOfType(MissingSettingsException.class).isThrownBy(() -> RequiredSettings.check(environment))
			.withMessageContaining("A required setting is missing")
			.withMessageContaining("JWT_SECRET");
	}

	@Test
	void namesEveryMissingSettingAtOnce() {
		MockEnvironment environment = new MockEnvironment();
		environment.setActiveProfiles("prod");

		assertThatExceptionOfType(MissingSettingsException.class).isThrownBy(() -> RequiredSettings.check(environment))
			.withMessageContaining("4 required settings are missing")
			.withMessageContaining("JWT_SECRET")
			.withMessageContaining("DB_URL")
			.withMessageContaining("DB_USERNAME")
			.withMessageContaining("DB_PASSWORD");
	}

	@ParameterizedTest
	@ValueSource(strings = { "", "   " })
	void treatsAnEmptySettingAsMissing(String blank) {
		MockEnvironment environment = prod().withProperty("spring.datasource.password", blank);

		assertThatExceptionOfType(MissingSettingsException.class).isThrownBy(() -> RequiredSettings.check(environment))
			.withMessageContaining("DB_PASSWORD")
			.withMessageNotContaining("DB_URL");
	}

	@Test
	void treatsAPlaceholderThatCannotBeResolvedAsMissing() {
		// What application-prod.yml leaves behind when the DB_URL variable is not set.
		MockEnvironment environment = prod().withProperty("spring.datasource.url", "${DB_URL}");

		assertThatExceptionOfType(MissingSettingsException.class).isThrownBy(() -> RequiredSettings.check(environment))
			.withMessageContaining("DB_URL");
	}

	@ParameterizedTest
	@ValueSource(strings = { "dev", "test" })
	void asksOnlyForTheSigningKeyWhileDeveloping(String profile) {
		MockEnvironment environment = new MockEnvironment().withProperty("helpdesk.jwt.secret", SECRET);
		environment.setActiveProfiles(profile, "demo");

		assertThatCode(() -> RequiredSettings.check(environment)).doesNotThrowAnyException();
	}

	/**
	 * The settings of a deployment are required unless this is clearly development, so that a
	 * misspelled profile name, or no profile at all, cannot skip the check it needs most.
	 */
	@ParameterizedTest
	@ValueSource(strings = { "prod", "production", "prod-eu", "staging" })
	void checksTheDatabaseSettingsForEveryStartThatIsNotDevelopment(String profile) {
		MockEnvironment environment = new MockEnvironment().withProperty("helpdesk.jwt.secret", SECRET);
		environment.setActiveProfiles(profile);

		assertThatExceptionOfType(MissingSettingsException.class).isThrownBy(() -> RequiredSettings.check(environment))
			.withMessageContaining("DB_URL")
			.withMessageContaining("DB_USERNAME")
			.withMessageContaining("DB_PASSWORD");
	}

	@Test
	void checksTheDatabaseSettingsWhenNoProfileIsActiveAtAll() {
		MockEnvironment environment = new MockEnvironment().withProperty("helpdesk.jwt.secret", SECRET);

		assertThatExceptionOfType(MissingSettingsException.class).isThrownBy(() -> RequiredSettings.check(environment))
			.withMessageContaining("DB_URL");
	}

	@Test
	void stillChecksTheDatabaseSettingsWhenDemoRunsNextToProd() {
		MockEnvironment environment = new MockEnvironment().withProperty("helpdesk.jwt.secret", SECRET);
		environment.setActiveProfiles("prod", "demo");

		assertThatExceptionOfType(MissingSettingsException.class).isThrownBy(() -> RequiredSettings.check(environment))
			.withMessageContaining("DB_URL");
	}

	@Test
	void repeatsNoValueOfASetting() {
		MockEnvironment environment = prod().withProperty("spring.datasource.password", "");

		assertThatExceptionOfType(MissingSettingsException.class).isThrownBy(() -> RequiredSettings.check(environment))
			.withMessageNotContaining(SECRET)
			.withMessageNotContaining("jdbc:postgresql://db.example.com:5432/live")
			.withMessageNotContaining("a-password");
	}

	@Test
	void keepsTheMissingSettingsForTheFailureAnalyzer() {
		MockEnvironment environment = new MockEnvironment();
		environment.setActiveProfiles("prod");

		MissingSettingsException thrown = catchThrowableOfType(MissingSettingsException.class,
				() -> RequiredSettings.check(environment));

		assertThat(thrown.missing()).hasSize(4);
	}

	@Test
	void runsWhenTheApplicationIsPrepared() {
		MockEnvironment environment = new MockEnvironment();
		environment.setActiveProfiles("dev");
		ConfigurableApplicationContext context = mock(ConfigurableApplicationContext.class);
		when(context.getEnvironment()).thenReturn(environment);
		var event = new ApplicationPreparedEvent(new SpringApplication(), new String[0],
				context);

		assertThatExceptionOfType(MissingSettingsException.class).isThrownBy(() -> new RequiredSettings().onApplicationEvent(event))
			.withMessageContaining("JWT_SECRET");
	}

	@Test
	void asksForTheAiSettingsOnlyWhenTheAiIsSwitchedOn() {
		MockEnvironment environment = prod().withProperty("helpdesk.ai.enabled", "true");

		assertThatExceptionOfType(MissingSettingsException.class).isThrownBy(() -> RequiredSettings.check(environment))
			.withMessageContaining("AI_SERVICE_URL")
			.withMessageContaining("AI_INTERNAL_TOKEN");
	}

	@ParameterizedTest
	@ValueSource(strings = { "false", "" })
	void asksForNoAiSettingWhenTheAiIsOff(String enabled) {
		MockEnvironment environment = prod().withProperty("helpdesk.ai.enabled", enabled);

		assertThatCode(() -> RequiredSettings.check(environment)).doesNotThrowAnyException();
	}

	@ParameterizedTest
	@ValueSource(strings = { "on", "yes", "1" })
	void readsTheAiSwitchTheSameWayTheSettingsThemselvesAreRead(String on) {
		MockEnvironment environment = prod().withProperty("helpdesk.ai.enabled", on);

		assertThatExceptionOfType(MissingSettingsException.class).isThrownBy(() -> RequiredSettings.check(environment))
			.withMessageContaining("AI_SERVICE_URL");
	}

	@Test
	void leavesAnAiSwitchThatIsNotABooleanToTheBindingToComplainAbout() {
		// Not this check's job to say what AI_ENABLED=maybe means: the properties binding reports it
		// by name and value. Letting the conversion failure out of here would replace that with a
		// stack trace from a point in the start that has nothing to turn it into a short note.
		MockEnvironment environment = prod().withProperty("helpdesk.ai.enabled", "maybe");

		assertThatCode(() -> RequiredSettings.check(environment)).doesNotThrowAnyException();
	}

	@Test
	void asksForNoAiSettingWhenNobodySaidAnythingAboutTheAi() {
		assertThatCode(() -> RequiredSettings.check(prod())).doesNotThrowAnyException();
	}

	@Test
	void acceptsAnAiThatHasBothItsSettings() {
		MockEnvironment environment = prod().withProperty("helpdesk.ai.enabled", "true")
			.withProperty("helpdesk.ai.service-url", "http://ai-service:8000")
			.withProperty("helpdesk.ai.internal-token", "a-secret");

		assertThatCode(() -> RequiredSettings.check(environment)).doesNotThrowAnyException();
	}

	@Test
	void repeatsNoAiToken() {
		MockEnvironment environment = prod().withProperty("helpdesk.ai.enabled", "true")
			.withProperty("helpdesk.ai.service-url", "http://ai-service:8000")
			.withProperty("helpdesk.ai.internal-token", "   ");

		assertThatExceptionOfType(MissingSettingsException.class).isThrownBy(() -> RequiredSettings.check(environment))
			.withMessageContaining("AI_INTERNAL_TOKEN")
			.withMessageNotContaining("a-secret");
	}

	private static MockEnvironment prod() {
		MockEnvironment environment = new MockEnvironment().withProperty("helpdesk.jwt.secret", SECRET)
			.withProperty("spring.datasource.url", "jdbc:postgresql://db.example.com:5432/live")
			.withProperty("spring.datasource.username", "helpdesk")
			.withProperty("spring.datasource.password", "a-password");
		environment.setActiveProfiles("prod");
		return environment;
	}

}
