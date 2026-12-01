package io.github.viveksadhu9725.helpdesk;

import java.util.UUID;

import org.springframework.boot.test.context.TestComponent;

import io.github.viveksadhu9725.helpdesk.auth.JwtService;
import io.github.viveksadhu9725.helpdesk.user.Role;
import io.github.viveksadhu9725.helpdesk.user.User;
import io.github.viveksadhu9725.helpdesk.user.UserRepository;

/**
 * Users and access tokens for API tests. The users have no usable password: tests call the API
 * with a token minted for them, which is exactly what a signed-in client sends.
 */
@TestComponent
public class TestUsers {

	private final UserRepository users;

	private final JwtService jwtService;

	public TestUsers(UserRepository users, JwtService jwtService) {
		this.users = users;
		this.jwtService = jwtService;
	}

	public User create(Role role) {
		return users.save(new User("user-" + UUID.randomUUID() + "@example.com", "not-a-real-hash", "Test User", role));
	}

	/** The {@code Authorization} header value for a new user with this role. */
	public String bearer(Role role) {
		return bearer(create(role));
	}

	public String bearer(User user) {
		return "Bearer " + jwtService.issueAccessToken(user).value();
	}

}
