package io.github.viveksadhu9725.helpdesk.common.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.oauth2.jwt.Jwt;

import io.github.viveksadhu9725.helpdesk.IntegrationTest;

@IntegrationTest
class SecurityConfigTest {

	@Autowired
	private ApplicationContext context;

	@Test
	void roleClaimBecomesASpringRoleAndSubjectBecomesTheName() {
		var jwt = Jwt.withTokenValue("token")
			.header("alg", "HS256")
			.subject("42")
			.claim("role", "AGENT")
			.issuedAt(Instant.parse("2026-03-01T10:00:00Z"))
			.expiresAt(Instant.parse("2026-03-01T10:15:00Z"))
			.build();

		var authentication = SecurityConfig.jwtAuthenticationConverter().convert(jwt);

		assertThat(authentication.getName()).isEqualTo("42");
		// Spring Security 7 also adds FACTOR_BEARER, which records how the user authenticated.
		assertThat(authentication.getAuthorities()).extracting(GrantedAuthority::getAuthority)
			.contains("ROLE_AGENT")
			.noneMatch(authority -> authority.startsWith("SCOPE_"));
	}

	@Test
	void noDefaultInMemoryUserIsCreated() {
		// Spring Boot logs a generated password when it creates this default user.
		assertThat(context.getBeanProvider(UserDetailsService.class).getIfAvailable()).isNull();
	}

}
