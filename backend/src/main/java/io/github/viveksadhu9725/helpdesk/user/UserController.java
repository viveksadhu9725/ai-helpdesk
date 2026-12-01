package io.github.viveksadhu9725.helpdesk.user;

import java.net.URI;
import java.util.Set;

import org.springframework.data.domain.Sort;
import org.springframework.data.domain.Sort.Direction;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import io.github.viveksadhu9725.helpdesk.common.security.CurrentUser;
import io.github.viveksadhu9725.helpdesk.common.web.PageRequests;
import io.github.viveksadhu9725.helpdesk.common.web.PageResponse;
import io.github.viveksadhu9725.helpdesk.user.dto.CreateUserRequest;
import io.github.viveksadhu9725.helpdesk.user.dto.UpdateUserRequest;
import io.github.viveksadhu9725.helpdesk.user.dto.UserResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;

/**
 * User administration, for admins only. The role check is done twice on purpose: a URL rule in
 * {@code SecurityConfig} refuses other roles before the request body is even read, and
 * {@code @PreAuthorize} here keeps the controller safe if that rule is ever changed.
 */
@RestController
@RequestMapping("/api/v1/users")
@PreAuthorize("hasRole('ADMIN')")
@Tag(name = "Users", description = "Admin only: list, view, create and change users")
@ApiResponse(responseCode = "401", description = "Missing, invalid or expired access token (UNAUTHORIZED)",
		content = @Content(mediaType = UserController.PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "403", description = "The caller is not, or no longer, an active admin (FORBIDDEN)",
		content = @Content(mediaType = UserController.PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
public class UserController {

	static final String PROBLEM_JSON = MediaType.APPLICATION_PROBLEM_JSON_VALUE;

	/** The properties the list may be sorted by. Anything else is a 400. */
	static final Set<String> SORTABLE_FIELDS = Set.of("createdAt", "email", "fullName", "role", "lastLoginAt");

	static final Sort DEFAULT_SORT = Sort.by(Direction.DESC, "createdAt");

	private final UserService userService;

	public UserController(UserService userService) {
		this.userService = userService;
	}

	@GetMapping
	@Operation(summary = "List users",
			description = "Filters are combined with AND. Sorted newest first unless `sort` is given.")
	@ApiResponse(responseCode = "200", description = "One page of users")
	@ApiResponse(responseCode = "400", description = "Invalid filter, page, size or sort (VALIDATION_FAILED)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	public PageResponse<UserResponse> list(
			@Parameter(description = "Only users with this role") @RequestParam(required = false) Role role,
			@Parameter(description = "Only active (true) or disabled (false) users")
			@RequestParam(required = false) Boolean active,
			@Parameter(description = "Text the email or full name contains, ignoring case", example = "asha")
			@RequestParam(required = false) @Size(max = 100, message = "Search text must be at most 100 characters long.") String q,
			@Parameter(description = "Page number, starting at 0") @RequestParam(defaultValue = "0") int page,
			@Parameter(description = "Page size, 1 to " + PageRequests.MAX_SIZE + "; larger values are capped")
			@RequestParam(defaultValue = "" + PageRequests.DEFAULT_SIZE) int size,
			@Parameter(description = "`field` or `field,asc|desc`. Fields: createdAt, email, fullName, role, lastLoginAt",
					example = "fullName,asc") @RequestParam(required = false) String sort,
			@AuthenticationPrincipal Jwt jwt) {
		return userService.list(CurrentUser.id(jwt), role, active, q,
				PageRequests.of(page, size, sort, SORTABLE_FIELDS, DEFAULT_SORT));
	}

	@GetMapping("/{id}")
	@Operation(summary = "Get one user")
	@ApiResponse(responseCode = "200", description = "The user")
	@ApiResponse(responseCode = "404", description = "No such user (NOT_FOUND)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	public UserResponse get(@PathVariable long id, @AuthenticationPrincipal Jwt jwt) {
		return userService.get(CurrentUser.id(jwt), id);
	}

	@PostMapping
	@Operation(summary = "Create a user",
			description = "Creates an active AGENT, ADMIN or CUSTOMER who can then sign in with the given password.")
	@ApiResponse(responseCode = "201", description = "Created; Location points to the new user")
	@ApiResponse(responseCode = "400", description = "Invalid fields (VALIDATION_FAILED, with an errors list)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "409", description = "The email is already registered (CONFLICT)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	public ResponseEntity<UserResponse> create(@Valid @RequestBody CreateUserRequest request,
			@AuthenticationPrincipal Jwt jwt) {
		UserResponse created = userService.create(CurrentUser.id(jwt), request);
		return ResponseEntity.created(URI.create("/api/v1/users/" + created.id())).body(created);
	}

	@PatchMapping("/{id}")
	@Operation(summary = "Change a user's name, role or active flag",
			description = "Only the fields in the body change. Deactivating a user or changing their role ends all "
					+ "their sessions. You can't change your own role or deactivate yourself, and the last active "
					+ "admin can't be demoted or deactivated.")
	@ApiResponse(responseCode = "200", description = "The updated user")
	@ApiResponse(responseCode = "400", description = "Invalid fields (VALIDATION_FAILED)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "404", description = "No such user (NOT_FOUND)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "409",
			description = "The change would demote or deactivate yourself or the last active admin (CONFLICT)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	public UserResponse update(@PathVariable long id, @Valid @RequestBody UpdateUserRequest request,
			@AuthenticationPrincipal Jwt jwt) {
		return userService.update(CurrentUser.id(jwt), id, request);
	}

}
