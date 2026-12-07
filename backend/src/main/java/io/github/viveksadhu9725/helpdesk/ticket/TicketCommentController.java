package io.github.viveksadhu9725.helpdesk.ticket;

import java.net.URI;
import java.util.Set;

import org.springframework.data.domain.Sort;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import io.github.viveksadhu9725.helpdesk.common.security.CurrentUser;
import io.github.viveksadhu9725.helpdesk.common.web.PageRequests;
import io.github.viveksadhu9725.helpdesk.common.web.PageResponse;
import io.github.viveksadhu9725.helpdesk.common.web.SingleParameters;
import io.github.viveksadhu9725.helpdesk.ticket.dto.CommentResponse;
import io.github.viveksadhu9725.helpdesk.ticket.dto.CreateCommentRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

/** The conversation on a ticket, for every signed-in user. Who sees what is decided in the service. */
@RestController
@RequestMapping("/api/v1/tickets/{ticketId}/comments")
@Tag(name = "Ticket comments", description = "Messages between the customer and the team, and internal notes that "
		+ "customers never see")
@ApiResponse(responseCode = "401",
		description = "Missing, invalid or expired access token, or the account was disabled (UNAUTHORIZED)",
		content = @Content(mediaType = TicketController.PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "404",
		description = "No such ticket or comment, or the caller may not see it (NOT_FOUND)",
		content = @Content(mediaType = TicketController.PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
public class TicketCommentController {

	private static final Set<String> SORTABLE_FIELDS = Set.of("createdAt");

	private static final Sort OLDEST_FIRST = Sort.by("createdAt");

	private final TicketCommentService commentService;

	public TicketCommentController(TicketCommentService commentService) {
		this.commentService = commentService;
	}

	@PostMapping
	@Operation(summary = "Comment on a ticket", description = "Customers write public comments on their own tickets; a "
			+ "ticket that was waiting for them goes back to IN_PROGRESS. Agents and admins can also write internal "
			+ "comments. Their first public comment counts as the first response. Both effects change the ticket and its "
			+ "`version`, so read it again before you change it.")
	@ApiResponse(responseCode = "201", description = "Created; Location points to the new comment")
	@ApiResponse(responseCode = "400", description = "Invalid body, or a customer asks for an internal comment "
			+ "(VALIDATION_FAILED)", content = @Content(mediaType = TicketController.PROBLEM_JSON,
					schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "409", description = "The ticket is closed (CONFLICT)",
			content = @Content(mediaType = TicketController.PROBLEM_JSON,
					schema = @Schema(implementation = ProblemDetail.class)))
	public ResponseEntity<CommentResponse> create(@PathVariable long ticketId,
			@Valid @RequestBody CreateCommentRequest request, @AuthenticationPrincipal Jwt jwt) {
		CommentResponse created = commentService.create(CurrentUser.id(jwt), ticketId, request);
		return ResponseEntity.created(URI.create("/api/v1/tickets/" + ticketId + "/comments/" + created.id()))
			.body(created);
	}

	@GetMapping
	@Operation(summary = "List the comments on a ticket", description = "Oldest first unless `sort` is given. "
			+ "Customers get no internal comments, and the totals don't count them.")
	@ApiResponse(responseCode = "200", description = "One page of comments")
	@ApiResponse(responseCode = "400", description = "Invalid page, size or sort (VALIDATION_FAILED)",
			content = @Content(mediaType = TicketController.PROBLEM_JSON,
					schema = @Schema(implementation = ProblemDetail.class)))
	public PageResponse<CommentResponse> list(@PathVariable long ticketId,
			@Parameter(description = "Page number, starting at 0") @RequestParam(defaultValue = "0") int page,
			@Parameter(description = "Page size, 1 to " + PageRequests.MAX_SIZE + "; larger values are capped")
			@RequestParam(defaultValue = "" + PageRequests.DEFAULT_SIZE) int size,
			@Parameter(description = "`createdAt,asc` or `createdAt,desc`", example = "createdAt,desc")
			@RequestParam(required = false) String sort, @AuthenticationPrincipal Jwt jwt,
			HttpServletRequest request) {
		SingleParameters.check(request, "page", "size", "sort");
		return commentService.list(CurrentUser.id(jwt), ticketId,
				PageRequests.of(page, size, sort, SORTABLE_FIELDS, OLDEST_FIRST));
	}

	@GetMapping("/{id}")
	@Operation(summary = "Get one comment")
	@ApiResponse(responseCode = "200", description = "The comment")
	public CommentResponse get(@PathVariable long ticketId, @PathVariable long id, @AuthenticationPrincipal Jwt jwt) {
		return commentService.get(CurrentUser.id(jwt), ticketId, id);
	}

}
