package io.github.viveksadhu9725.helpdesk.user;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class UserTest {

	private static final String HASH = "$2a$12$abcdefghijklmnopqrstuuJ1v4YvQ2pE8l6Gq3nS0mXyZcB7kD5eW";

	@Test
	void newUserIsActiveWithNormalizedEmail() {
		var user = new User("  Asha@Example.COM ", HASH, "Asha", Role.CUSTOMER);

		assertThat(user.getEmail()).isEqualTo("asha@example.com");
		assertThat(user.isActive()).isTrue();
	}

	@Test
	void toStringDoesNotContainThePasswordHash() {
		var user = new User("asha@example.com", HASH, "Asha", Role.CUSTOMER);

		assertThat(user.toString()).contains("asha@example.com").doesNotContain(HASH);
	}

	@Test
	void unsavedUsersAreOnlyEqualToThemselves() {
		var first = new User("asha@example.com", HASH, "Asha", Role.CUSTOMER);
		var second = new User("asha@example.com", HASH, "Asha", Role.CUSTOMER);

		assertThat(first).isEqualTo(first).isNotEqualTo(second);
	}

	@Test
	void usersWithTheSameIdAreEqual() {
		var first = withId(new User("asha@example.com", HASH, "Asha", Role.CUSTOMER), 7L);
		var second = withId(new User("other@example.com", HASH, "Other", Role.AGENT), 7L);

		assertThat(first).isEqualTo(second).hasSameHashCodeAs(second);
	}

	@Test
	void userStaysInHashSetAfterGettingAnId() {
		var user = new User("asha@example.com", HASH, "Asha", Role.CUSTOMER);
		var set = new HashSet<User>();
		set.add(user);

		withId(user, 42L);

		assertThat(set).contains(user);
	}

	private static User withId(User user, Long id) {
		// The database assigns ids; tests set the field directly to simulate a saved row.
		ReflectionTestUtils.setField(user, "id", id);
		return user;
	}

}
