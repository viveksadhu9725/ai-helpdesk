package io.github.viveksadhu9725.helpdesk.ticket;

import java.util.Set;

import org.springframework.data.domain.Sort;
import org.springframework.http.ProblemDetail;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import io.github.viveksadhu9725.helpdesk.common.security.CurrentUser;
import io.github.viveksadhu9725.helpdesk.common.web.PageRequests;
import io.github.viveksadhu9725.helpdesk.common.web.PageResponse;
import io.github.viveksadhu9725.helpdesk.common.web.SingleParameters;
import io.github.viveksadhu9725.helpdesk.ticket.dto.TicketEventResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;

/** The history of a ticket. Who may read it is decided in the service. */
@RestController
@RequestMapping("/api/v1/tickets/{ticketId}/events")
@Tag(name = "Ticket events", description = "What happened to a ticket, when and by whom. Agents and admins only")
public class TicketEventController {

	private static final Set<String> SORTABLE_FIELDS = Set.of("createdAt");

	private static final Sort OLDEST_FIRST = Sort.by("createdAt");

	private final TicketEventService eventService;

	public TicketEventController(TicketEventService eventService) {
		this.eventService = eventService;
	}

	@GetMapping
	@Operation(summary = "Read the history of a ticket", description = "Oldest first unless `sort` is given. Events "
			+ "are written by the application with every change; nobody can add, edit or delete them.")
	@ApiResponse(responseCode = "200", description = "One page of events")
	@ApiResponse(responseCode = "400", description = "Invalid page, size or sort (VALIDATION_FAILED)",
			content = @Content(mediaType = TicketController.PROBLEM_JSON,
					schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "401",
			description = "Missing, invalid or expired access token, or the account was disabled (UNAUTHORIZED)",
			content = @Content(mediaType = TicketController.PROBLEM_JSON,
					schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "403", description = "The caller is the customer of this ticket (FORBIDDEN)",
			content = @Content(mediaType = TicketController.PROBLEM_JSON,
					schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "404", description = "No such ticket, or the caller may not see it (NOT_FOUND)",
			content = @Content(mediaType = TicketController.PROBLEM_JSON,
					schema = @Schema(implementation = ProblemDetail.class)))
	public PageResponse<TicketEventResponse> list(@PathVariable long ticketId,
			@Parameter(description = "Page number, starting at 0") @RequestParam(defaultValue = "0") int page,
			@Parameter(description = "Page size, 1 to " + PageRequests.MAX_SIZE + "; larger values are capped")
			@RequestParam(defaultValue = "" + PageRequests.DEFAULT_SIZE) int size,
			@Parameter(description = "`createdAt,asc` or `createdAt,desc`", example = "createdAt,desc")
			@RequestParam(required = false) String sort, @AuthenticationPrincipal Jwt jwt,
			HttpServletRequest request) {
		SingleParameters.check(request, "page", "size", "sort");
		return eventService.list(CurrentUser.id(jwt), ticketId,
				PageRequests.of(page, size, sort, SORTABLE_FIELDS, OLDEST_FIRST));
	}

}
