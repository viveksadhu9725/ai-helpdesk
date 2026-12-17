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
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;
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

	/**
	 * What a browser is allowed to load for a page this API serves. {@code frame-ancestors 'none'}
	 * is the modern half of "no framing" and {@code X-Frame-Options: DENY}, which Spring Security
	 * sends by default, is the half older browsers read; keeping both costs nothing.
	 *
	 * <p>{@code style-src} has to allow inline styles for Swagger UI to render. Everything else is
	 * {@code 'self'} or closed, and {@code SecurityHeadersTest} fails if a directive is dropped.
	 */
	static final String CONTENT_SECURITY_POLICY = "default-src 'self'; "
			+ "script-src 'self'; "
			+ "style-src 'self' 'unsafe-inline'; "
			+ "img-src 'self' data:; "
			+ "font-src 'self'; "
			+ "connect-src 'self'; "
			+ "object-src 'none'; "
			+ "base-uri 'self'; "
			+ "form-action 'self'; "
			+ "frame-ancestors 'none'";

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
			.headers(headers -> headers
				// Spring Security already sends X-Content-Type-Options: nosniff, X-Frame-Options:
				// DENY and, over https, Strict-Transport-Security. Two are missing from its servlet
				// defaults and are added here.
				//
				// The policy has to let Swagger UI run, which is the one page this API serves and
				// the only thing a visitor is asked to click. Checked against the webjar it serves
				// rather than guessed: its index.html carries no inline <script> (the initialiser is
				// a separate file), so scripts stay 'self' with no 'unsafe-inline'.
				//
				// style-src keeps 'unsafe-inline' as the cautious choice rather than a proven
				// requirement: the page renders with it (checked in a browser) and I have not
				// checked whether it renders without. Written down honestly in D79 rather than
				// justified by a mechanism I had not verified.
				//
				// data: IS needed in img-src, which is worth stating because it looks like a
				// gratuitous relaxation: swagger-ui.css carries twenty data:image/svg URIs on
				// live controls - .checkbox, .copy-to-clipboard, .dialog-ux and .model-toggle.
				// (Its favicons are ordinary files, and the four data: PNGs belong to debug-grid
				// rules nothing ever applies, so neither of those is the reason.)
				.contentSecurityPolicy(policy -> policy.policyDirectives(CONTENT_SECURITY_POLICY))
				// Not a default of the servlet stack, unlike the reactive one. An API has no use for
				// sending its own addresses to anywhere else, so nothing is sent.
				.referrerPolicy(referrer -> referrer.policy(ReferrerPolicy.NO_REFERRER)))
			.authorizeHttpRequests(auth -> auth
				.requestMatchers(PUBLIC_AUTH_ENDPOINTS).permitAll()
				.requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/**", "/actuator/info").permitAll()
				.requestMatchers(API_DOCS).permitAll()
				// Servlet error dispatches keep the status of the original failure.
				.requestMatchers("/error").permitAll()
				// User admin. Checked here, before the body is read, so other roles get a 403 and
				// never a validation error. The controller's @PreAuthorize checks again.
				.requestMatchers("/api/v1/users", "/api/v1/users/**").hasRole("ADMIN")
				// Configuration: everyone signed in reads categories and SLA policies; only admins
				// change them. Settings are admin-only, reads included.
				.requestMatchers(HttpMethod.GET, CONFIGURATION_READS).authenticated()
				.requestMatchers(CONFIGURATION_READS).hasRole("ADMIN")
				.requestMatchers("/api/v1/settings", "/api/v1/settings/**").hasRole("ADMIN")
				.requestMatchers("/api/v1/reports/**").hasAnyRole("AGENT", "ADMIN")
				// The knowledge base, admins only. Checked here rather than only by @PreAuthorize so
				// that a customer's upload is refused before the 10 MB body is read off the socket.
				.requestMatchers("/api/v1/kb/**").hasRole("ADMIN")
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
