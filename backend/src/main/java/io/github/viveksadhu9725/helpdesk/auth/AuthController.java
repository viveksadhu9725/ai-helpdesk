package io.github.viveksadhu9725.helpdesk.auth;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.github.viveksadhu9725.helpdesk.auth.dto.AuthResponse;
import io.github.viveksadhu9725.helpdesk.auth.dto.LoginRequest;
import io.github.viveksadhu9725.helpdesk.auth.dto.RegisterRequest;
import io.github.viveksadhu9725.helpdesk.user.dto.UserResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

/**
 * Sign-up, login and the current user. Sign-up and login return {@code ResponseEntity} so the
 * refresh-token cookie can be added to the same responses later.
 */
@RestController
@RequestMapping("/api/v1/auth")
@Tag(name = "Authentication", description = "Sign up, log in and get the current user")
public class AuthController {

	/** Error responses are documented as RFC 9457 problem details, not as the success type. */
	private static final String PROBLEM_JSON = MediaType.APPLICATION_PROBLEM_JSON_VALUE;

	private final AuthService authService;

	public AuthController(AuthService authService) {
		this.authService = authService;
	}

	@PostMapping("/register")
	@SecurityRequirements
	@Operation(summary = "Create a customer account",
			description = "Creates an active CUSTOMER and signs it in. Returns a 15-minute access token.")
	@ApiResponse(responseCode = "201", description = "Account created")
	@ApiResponse(responseCode = "400", description = "Invalid fields (VALIDATION_FAILED, with an errors list)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "409", description = "The email is already registered (CONFLICT)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	public ResponseEntity<AuthResponse> register(@Valid @RequestBody RegisterRequest request) {
		return ResponseEntity.status(HttpStatus.CREATED).body(authService.register(request));
	}

	@PostMapping("/login")
	@SecurityRequirements
	@Operation(summary = "Log in with email and password",
			description = "Returns a 15-minute access token. At most 5 attempts per minute per client and email.")
	@ApiResponse(responseCode = "200", description = "Logged in")
	@ApiResponse(responseCode = "401", description = "Invalid email or password (UNAUTHORIZED)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "403", description = "The account is disabled (FORBIDDEN)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "429", description = "Too many attempts; see the Retry-After header (RATE_LIMITED)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	public ResponseEntity<AuthResponse> login(@Valid @RequestBody LoginRequest request,
			HttpServletRequest httpRequest) {
		// The direct peer address. Behind a reverse proxy this needs forwarded-header support
		// configured at deploy time, or every client would share the proxy's address.
		return ResponseEntity.ok(authService.login(request, httpRequest.getRemoteAddr()));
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

}
