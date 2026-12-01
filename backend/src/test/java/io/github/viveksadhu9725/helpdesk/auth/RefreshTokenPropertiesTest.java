package io.github.viveksadhu9725.helpdesk.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.io.IOException;
import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.PropertySourcesPlaceholdersResolver;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.io.ClassPathResource;

class RefreshTokenPropertiesTest {

	private static final Duration TTL = Duration.ofDays(7);

	private static final Duration GRACE = Duration.ofSeconds(10);

	@Test
	void acceptsValidSettings() {
		var properties = new RefreshTokenProperties(TTL, GRACE, true, "0 30 3 * * *");

		assertThat(properties.ttl()).isEqualTo(TTL);
		assertThat(properties.reuseGracePeriod()).isEqualTo(GRACE);
		assertThat(properties.cookieSecure()).isTrue();
	}

	@Test
	void productionUsesSecureCookiesAndTheDocumentedDefaults() throws IOException {
		RefreshTokenProperties properties = bind("application-prod.yml", "application.yml");

		assertThat(properties.cookieSecure()).isTrue();
		assertThat(properties.ttl()).isEqualTo(Duration.ofDays(7));
		assertThat(properties.reuseGracePeriod()).isEqualTo(Duration.ofSeconds(10));
		assertThat(properties.cleanupCron()).isEqualTo("0 30 3 * * *");
	}

	@Test
	void onlyTheDevProfileTurnsSecureCookiesOff() throws IOException {
		assertThat(bind("application-dev.yml", "application.yml").cookieSecure()).isFalse();
	}

	@Test
	void ttlMustBePositive() {
		assertThatIllegalArgumentException().isThrownBy(() -> new RefreshTokenProperties(Duration.ZERO, GRACE, true, "-"))
			.withMessageContaining("JWT_REFRESH_TTL");
		assertThatIllegalArgumentException().isThrownBy(() -> new RefreshTokenProperties(null, GRACE, true, "-"))
			.withMessageContaining("JWT_REFRESH_TTL");
	}

	@Test
	void graceWindowMayBeZeroButNotNegative() {
		assertThat(new RefreshTokenProperties(TTL, Duration.ZERO, true, "-").reuseGracePeriod()).isZero();
		assertThatIllegalArgumentException()
			.isThrownBy(() -> new RefreshTokenProperties(TTL, Duration.ofSeconds(-1), true, "-"))
			.withMessageContaining("reuse-grace-period");
	}

	@Test
	void graceWindowMustBeShorterThanTheTokenLifetime() {
		assertThatIllegalArgumentException()
			.isThrownBy(() -> new RefreshTokenProperties(Duration.ofMinutes(1), Duration.ofMinutes(1), true, "-"))
			.withMessageContaining("reuse-grace-period");
	}

	/** Binds the settings from the given files only (first file wins), without the shell's variables. */
	private static RefreshTokenProperties bind(String... files) throws IOException {
		MutablePropertySources sources = new MutablePropertySources();
		YamlPropertySourceLoader loader = new YamlPropertySourceLoader();
		for (String file : files) {
			loader.load(file, new ClassPathResource(file)).forEach(sources::addLast);
		}
		Binder binder = new Binder(ConfigurationPropertySources.from(sources),
				new PropertySourcesPlaceholdersResolver(sources));
		return binder.bind("helpdesk.refresh-token", RefreshTokenProperties.class).get();
	}

}
