package io.github.viveksadhu9725.helpdesk.auth;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.github.viveksadhu9725.helpdesk.auth.dto.AuthResponse;
import io.github.viveksadhu9725.helpdesk.auth.dto.ChangePasswordRequest;
import io.github.viveksadhu9725.helpdesk.auth.dto.LoginRequest;
import io.github.viveksadhu9725.helpdesk.auth.dto.RegisterRequest;
import io.github.viveksadhu9725.helpdesk.common.error.ForbiddenException;
import io.github.viveksadhu9725.helpdesk.common.security.CurrentUser;
import io.github.viveksadhu9725.helpdesk.user.dto.UserResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

/**
 * Sign-up, login, refresh, logout, password change and the current user.
 *
 * <p>Sign-up, login and refresh return the access token in the body and the refresh token in an
 * HttpOnly cookie (see {@link RefreshTokenCookies}), which page scripts can't read.
 */
@RestController
@RequestMapping("/api/v1/auth")
@Tag(name = "Authentication", description = "Sign up, log in, refresh the session, log out and get the current user")
public class AuthController {

	/**
	 * Refresh and logout are authenticated by the cookie alone, which a browser attaches by itself.
	 * They also require this header: a cross-site HTML form can't set custom headers, and a
	 * cross-site script can only send one after a CORS check this API never allows.
	 */
	static final String REQUESTED_WITH_HEADER = "X-Requested-With";

	static final String REQUESTED_WITH_VALUE = "helpdesk";

	static final String MISSING_HEADER = "This request must include the header X-Requested-With: helpdesk";

	/** Error responses are documented as RFC 9457 problem details, not as the success type. */
	private static final String PROBLEM_JSON = MediaType.APPLICATION_PROBLEM_JSON_VALUE;

	private final AuthService authService;

	private final RefreshTokenCookies cookies;

	public AuthController(AuthService authService, RefreshTokenCookies cookies) {
		this.authService = authService;
		this.cookies = cookies;
	}

	@PostMapping("/register")
	@SecurityRequirements
	@Operation(summary = "Create a customer account",
			description = "Creates an active CUSTOMER and signs it in. Returns a 15-minute access token and "
					+ "sets the refresh-token cookie.")
	@ApiResponse(responseCode = "201", description = "Account created; Set-Cookie carries the refresh token")
	@ApiResponse(responseCode = "400", description = "Invalid fields (VALIDATION_FAILED, with an errors list)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "409", description = "The email is already registered (CONFLICT)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	public ResponseEntity<AuthResponse> register(@Valid @RequestBody RegisterRequest request) {
		return withRefreshCookie(ResponseEntity.status(HttpStatus.CREATED), authService.register(request));
	}

	@PostMapping("/login")
	@SecurityRequirements
	@Operation(summary = "Log in with email and password",
			description = "Returns a 15-minute access token and sets the refresh-token cookie. "
					+ "At most 5 attempts per minute per client and email.")
	@ApiResponse(responseCode = "200", description = "Logged in; Set-Cookie carries the refresh token")
	@ApiResponse(responseCode = "400", description = "Email or password missing (VALIDATION_FAILED)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "401", description = "Invalid email or password (UNAUTHORIZED)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "403", description = "The account is disabled (FORBIDDEN)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "429", description = "Too many attempts; see the Retry-After header (RATE_LIMITED)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	public ResponseEntity<AuthResponse> login(@Valid @RequestBody LoginRequest request,
			HttpServletRequest httpRequest) {
		// The visitor's address, not the proxy's: the prod profile has the server take it from the
		// CDN's own CF-Connecting-IP header, and trust that header only from a loopback peer, so a
		// client cannot choose its own (application-prod.yml, ForwardedHeadersTest). X-Forwarded-For
		// is not read at all. Without that configuration this is the peer, which is the proxy.
		return withRefreshCookie(ResponseEntity.ok(), authService.login(request, httpRequest.getRemoteAddr()));
	}

	@PostMapping("/refresh")
	@SecurityRequirements
	@Operation(summary = "Get a new access token with the refresh-token cookie",
			description = "Reads the refresh token from the helpdesk_refresh cookie (the browser sends it by "
					+ "itself) and needs no body or Authorization header. Returns a new 15-minute access token "
					+ "and replaces the cookie with a new refresh token: each one works only once.")
	@ApiResponse(responseCode = "200", description = "New access token; Set-Cookie carries the next refresh token")
	@ApiResponse(responseCode = "401",
			description = "Missing, unknown, expired, revoked or reused refresh token (UNAUTHORIZED)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "403", description = "The X-Requested-With: helpdesk header is missing (FORBIDDEN)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	public ResponseEntity<AuthResponse> refresh(
			@Parameter(in = ParameterIn.HEADER, required = true, example = REQUESTED_WITH_VALUE,
					description = "Must be \"helpdesk\"") @RequestHeader(name = REQUESTED_WITH_HEADER,
							required = false) String requestedWith,
			@Parameter(hidden = true) @CookieValue(name = RefreshTokenCookies.NAME,
					required = false) String refreshToken) {
		requireRequestedWithHeader(requestedWith);
		return withRefreshCookie(ResponseEntity.ok(), authService.refresh(refreshToken));
	}

	@PostMapping("/logout")
	@SecurityRequirements
	@Operation(summary = "Log out",
			description = "Revokes the session of the refresh-token cookie and clears the cookie. Works without "
					+ "an access token, or with an expired one, and succeeds even when there is no session. "
					+ "The client must also forget its access token.")
	@ApiResponse(responseCode = "204", description = "Logged out; Set-Cookie clears the cookie")
	@ApiResponse(responseCode = "403", description = "The X-Requested-With: helpdesk header is missing (FORBIDDEN)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	public ResponseEntity<Void> logout(
			@Parameter(in = ParameterIn.HEADER, required = true, example = REQUESTED_WITH_VALUE,
					description = "Must be \"helpdesk\"") @RequestHeader(name = REQUESTED_WITH_HEADER,
							required = false) String requestedWith,
			@Parameter(hidden = true) @CookieValue(name = RefreshTokenCookies.NAME,
					required = false) String refreshToken) {
		requireRequestedWithHeader(requestedWith);
		authService.logout(refreshToken);
		return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, cookies.clear().toString()).build();
	}

	@GetMapping("/me")
	@Operation(summary = "Get the signed-in user")
	@ApiResponse(responseCode = "200", description = "The current user")
	@ApiResponse(responseCode = "401",
			description = "Missing, invalid or expired token, or the account is gone or disabled",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	public UserResponse me(@AuthenticationPrincipal Jwt jwt) {
		return authService.currentUser(jwt.getSubject());
	}

	@PostMapping("/change-password")
	@Operation(summary = "Change your own password",
			description = "Needs the current password. Ends every other session of the user; the session of the "
					+ "refresh-token cookie sent with this request stays signed in (without the cookie, every session "
					+ "ends). Shares the login rate limit.")
	@ApiResponse(responseCode = "204", description = "Password changed")
	@ApiResponse(responseCode = "400",
			description = "The new password breaks the rules or equals the current one (VALIDATION_FAILED)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "401",
			description = "Wrong current password, or a missing, invalid or expired access token (UNAUTHORIZED)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "429", description = "Too many attempts; see the Retry-After header (RATE_LIMITED)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	public ResponseEntity<Void> changePassword(@Valid @RequestBody ChangePasswordRequest request,
			@AuthenticationPrincipal Jwt jwt,
			@Parameter(hidden = true) @CookieValue(name = RefreshTokenCookies.NAME,
					required = false) String refreshToken,
			HttpServletRequest httpRequest) {
		// The cookie only decides which session survives. The request itself is authenticated by
		// the bearer token, which a cross-site request can't carry, so no extra CSRF header is needed.
		authService.changePassword(CurrentUser.id(jwt), request, refreshToken, httpRequest.getRemoteAddr());
		return ResponseEntity.noContent().build();
	}

	private ResponseEntity<AuthResponse> withRefreshCookie(ResponseEntity.BodyBuilder response, AuthSession session) {
		return response.header(HttpHeaders.SET_COOKIE, cookies.create(session.refreshToken()).toString())
			.body(session.response());
	}

	/** Checked before the cookie is even looked at, so a forged request never touches a session. */
	private static void requireRequestedWithHeader(String value) {
		if (!REQUESTED_WITH_VALUE.equals(value)) {
			throw new ForbiddenException(MISSING_HEADER);
		}
	}

}
