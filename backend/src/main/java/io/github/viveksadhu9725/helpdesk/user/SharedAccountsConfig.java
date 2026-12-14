package io.github.viveksadhu9725.helpdesk.user;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/**
 * Without the demo profile no account is shared, and that answer is a bean here rather than a
 * missing one. The demo profile supplies {@code DemoAccounts} instead; the two profile conditions
 * are opposites, so exactly one of them exists and nothing depends on the order beans are found in.
 */
@Configuration(proxyBeanMethods = false)
public class SharedAccountsConfig {

	@Bean
	@Profile("!demo")
	public SharedAccounts noSharedAccounts() {
		return email -> false;
	}

}
