package io.github.viveksadhu9725.helpdesk.demo;

import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import io.github.viveksadhu9725.helpdesk.user.EmailNormalizer;
import io.github.viveksadhu9725.helpdesk.user.SharedAccounts;

/**
 * The people {@link DemoDataSeeder} creates. Their passwords are published - one for each role -
 * so everyone who signs in as "the demo customer" is signing in as the same account, and none of
 * them may change its password.
 *
 * <p>The addresses come from the same file the seeder reads, so the two can't drift apart: an
 * account that appears in the demo is shared by that fact alone, with nothing to keep in step by
 * hand.
 *
 * <p>Accounts a visitor creates themselves are not in it, which is what the refusal points them at.
 */
@Component
@Profile("demo")
class DemoAccounts implements SharedAccounts {

	private final Set<String> emails;

	DemoAccounts() {
		this.emails = DemoContent.load()
			.people()
			.keySet()
			.stream()
			.map(DemoContent::email)
			.map(EmailNormalizer::normalize)
			.collect(Collectors.toUnmodifiableSet());
	}

	@Override
	public boolean isShared(String normalizedEmail) {
		return emails.contains(normalizedEmail);
	}

}
