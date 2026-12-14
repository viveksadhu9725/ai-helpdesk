package io.github.viveksadhu9725.helpdesk.common.security;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * HTTP security rules: a stateless API where every request carries its own access token
 * ({@code Authorization: Bearer <jwt>}), checked by Spring Security's resource-server filter with
 * the decoder from {@link JwtConfig}.
 *
 * <p>{@code @EnableMethodSecurity} turns on {@code @PreAuthorize} for role checks on service and
 * controller methods.
 */
@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

	/** OpenAPI JSON and Swagger UI stay public: the deployment is a public demo. */
	private static final String[] API_DOCS = { "/v3/api-docs", "/v3/api-docs/**", "/swagger-ui/**",
			"/swagger-ui.html" };

	/**
	 * Sign-up and login are how a client gets a token in the first place. Refresh and logout are
	 * authenticated by the refresh-token cookie instead of an access token, so that they still
	 * work after the access token has expired.
	 */
	private static final RequestMatcher PUBLIC_AUTH_ENDPOINTS = new OrRequestMatcher(
			PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/v1/auth/register"),
			PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/v1/auth/login"),
			PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/v1/auth/refresh"),
			PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/v1/auth/logout"));

	/** Readable by every signed-in user with GET; any other method needs the admin role. */
	private static final String[] CONFIGURATION_READS = { "/api/v1/categories", "/api/v1/categories/**",
			"/api/v1/sla-policies", "/api/v1/sla-policies/**" };

	@Bean
	public SecurityFilterChain securityFilterChain(HttpSecurity http,
			@Qualifier("handlerExceptionResolver") HandlerExceptionResolver exceptionResolver) throws Exception {
		ProblemDetailSecurityHandler problemHandler = new ProblemDetailSecurityHandler(exceptionResolver);
		http
			// Access tokens travel in a header that browsers never add on their own, so a cross-site
			// request can't carry them. The one cookie (refresh token) is SameSite=Strict, and its
			// endpoints also require a custom header (see AuthController and DECISIONS).
			.csrf(csrf -> csrf.disable())
			.sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
			.formLogin(form -> form.disable())
			.httpBasic(basic -> basic.disable())
			// No server-side session to end; logging out is an API endpoint of its own.
			.logout(logout -> logout.disable())
			.authorizeHttpRequests(auth -> auth
				.requestMatchers(PUBLIC_AUTH_ENDPOINTS).permitAll()
				.requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/**", "/actuator/info").permitAll()
				.requestMatchers(API_DOCS).permitAll()
				// Servlet error dispatches keep the status of the original failure.
				.requestMatchers("/error").permitAll()
				// User admin. Checked here, before the body is read, so other roles get a 403 and
				// never a validation error. The controller's @PreAuthorize checks again.
				.requestMatchers("/api/v1/users", "/api/v1/users/**").hasRole("ADMIN")
				// Temporary, and goes away with RequestOriginController. Sign-up is public and has
				// no rate limit of its own, so "authenticated" on the public demo means "anyone who
				// can send one POST". This does not make the probe secret - the demo agent's
				// password is published in the README - it only keeps it off accounts a stranger
				// created for themselves, and would mean something if those passwords were rotated.
				.requestMatchers("/api/v1/diagnostics/**").hasAnyRole("AGENT", "ADMIN")
				// Configuration: everyone signed in reads categories and SLA policies; only admins
				// change them. Settings are admin-only, reads included.
				.requestMatchers(HttpMethod.GET, CONFIGURATION_READS).authenticated()
				.requestMatchers(CONFIGURATION_READS).hasRole("ADMIN")
				.requestMatchers("/api/v1/settings", "/api/v1/settings/**").hasRole("ADMIN")
				.requestMatchers("/api/v1/reports/**").hasAnyRole("AGENT", "ADMIN")
				.anyRequest().authenticated())
			.oauth2ResourceServer(resourceServer -> resourceServer
				.bearerTokenResolver(bearerTokenResolver())
				.jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter()))
				.authenticationEntryPoint(problemHandler)
				.accessDeniedHandler(problemHandler))
			.exceptionHandling(exceptions -> exceptions
				.authenticationEntryPoint(problemHandler)
				.accessDeniedHandler(problemHandler));
		return http.build();
	}

	/**
	 * Reads the token from the {@code Authorization} header, except on the public auth endpoints.
	 * The bearer filter runs before the URL rules, so without this a client that still sends its
	 * expired token would get a 401 from the very endpoints that give it a new one or log it out.
	 */
	static BearerTokenResolver bearerTokenResolver() {
		DefaultBearerTokenResolver headerResolver = new DefaultBearerTokenResolver();
		return request -> PUBLIC_AUTH_ENDPOINTS.matches(request) ? null : headerResolver.resolve(request);
	}

	/**
	 * Turns the token's {@code role} claim into a Spring authority with the {@code ROLE_} prefix
	 * ({@code CUSTOMER} becomes {@code ROLE_CUSTOMER}), so {@code hasRole('ADMIN')} works. The
	 * authentication's name is the token subject, the user id.
	 */
	static JwtAuthenticationConverter jwtAuthenticationConverter() {
		JwtGrantedAuthoritiesConverter authorities = new JwtGrantedAuthoritiesConverter();
		authorities.setAuthoritiesClaimName(JwtConfig.ROLE_CLAIM);
		authorities.setAuthorityPrefix("ROLE_");
		JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
		converter.setJwtGrantedAuthoritiesConverter(authorities);
		return converter;
	}

}
