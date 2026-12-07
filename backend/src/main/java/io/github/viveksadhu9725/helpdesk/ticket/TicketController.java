package io.github.viveksadhu9725.helpdesk.ticket;

import java.net.URI;
import java.time.Instant;
import java.util.List;

import org.springframework.http.MediaType;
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
import io.github.viveksadhu9725.helpdesk.sla.Priority;
import io.github.viveksadhu9725.helpdesk.ticket.dto.CreateTicketRequest;
import io.github.viveksadhu9725.helpdesk.ticket.dto.TicketResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** Tickets, for every signed-in user. Which tickets and fields depends on the role; the service decides. */
@RestController
@RequestMapping("/api/v1/tickets")
@Tag(name = "Tickets", description = "Customers raise tickets and see their own; agents and admins see all of them")
@ApiResponse(responseCode = "401",
		description = "Missing, invalid or expired access token, or the account was disabled (UNAUTHORIZED)",
		content = @Content(mediaType = TicketController.PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
public class TicketController {

	static final String PROBLEM_JSON = MediaType.APPLICATION_PROBLEM_JSON_VALUE;

	private final TicketService ticketService;

	public TicketController(TicketService ticketService) {
		this.ticketService = ticketService;
	}

	@PostMapping
	@Operation(summary = "Create a ticket", description = "Customers create tickets for themselves, always with "
			+ "priority MEDIUM. Agents and admins create them for a customer (`customerId`) and may set the priority.")
	@ApiResponse(responseCode = "201", description = "Created; Location points to the new ticket")
	@ApiResponse(responseCode = "400", description = "Invalid fields, or fields the caller may not set (VALIDATION_FAILED)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	public ResponseEntity<TicketResponse> create(@Valid @RequestBody CreateTicketRequest request,
			@AuthenticationPrincipal Jwt jwt) {
		TicketResponse created = ticketService.create(CurrentUser.id(jwt), request);
		return ResponseEntity.created(URI.create("/api/v1/tickets/" + created.id())).body(created);
	}

	@GetMapping("/{id}")
	@Operation(summary = "Get one ticket")
	@ApiResponse(responseCode = "200", description = "The ticket")
	@ApiResponse(responseCode = "404", description = "No such ticket, or it belongs to another customer (NOT_FOUND)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	public TicketResponse get(@PathVariable long id, @AuthenticationPrincipal Jwt jwt) {
		return ticketService.get(CurrentUser.id(jwt), id);
	}

	@GetMapping
	@Operation(summary = "List tickets", description = "Customers get their own tickets, agents and admins all of "
			+ "them. A ticket must match every filter that is given; several statuses or priorities mean any of "
			+ "them. Sorted newest first unless `sort` is given.")
	@ApiResponse(responseCode = "200", description = "One page of tickets")
	@ApiResponse(responseCode = "400", description = "Invalid filter, page, size or sort, or a filter only "
			+ "agents and admins may use (VALIDATION_FAILED)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	public PageResponse<TicketResponse> list(
			@Parameter(description = "Only tickets with one of these statuses")
			@RequestParam(required = false) List<TicketStatus> status,
			@Parameter(description = "Only tickets with one of these priorities")
			@RequestParam(required = false) List<Priority> priority,
			@Parameter(description = "Only tickets in this category", example = "2")
			@RequestParam(required = false) Long categoryId,
			@Parameter(description = "Agents and admins only: tickets assigned to this user", example = "3")
			@RequestParam(required = false) Long assigneeId,
			@Parameter(description = "Agents and admins only: tickets without (true) or with (false) an assignee")
			@RequestParam(required = false) Boolean unassigned,
			@Parameter(description = "Agents and admins only: tickets of this customer", example = "7")
			@RequestParam(required = false) Long customerId,
			@Parameter(description = "Agents and admins only: tickets that missed a deadline (true) or none (false)")
			@RequestParam(required = false) Boolean breached,
			@Parameter(description = "Words that must all appear in the title or description, ignoring case, also as "
					+ "part of a longer word. At most 10 words. Finds ticket numbers too: `HD-1042`, `1042` or `104`", example = "receipt")
			@RequestParam(required = false) @Size(max = 100, message = "Search text must be at most 100 characters long.")
			@Pattern(regexp = CreateTicketRequest.STORABLE, message = "Search text must not contain invalid characters.") String q,
			@Parameter(description = "Created at or after this moment", example = "2026-12-01T00:00:00Z")
			@RequestParam(required = false) Instant createdFrom,
			@Parameter(description = "Created before this moment", example = "2027-01-01T00:00:00Z")
			@RequestParam(required = false) Instant createdTo,
			@Parameter(description = "Page number, starting at 0") @RequestParam(defaultValue = "0") int page,
			@Parameter(description = "Page size, 1 to " + PageRequests.MAX_SIZE + "; larger values are capped")
			@RequestParam(defaultValue = "" + PageRequests.DEFAULT_SIZE) int size,
			@Parameter(description = "`field` or `field,asc|desc`. Fields: createdAt, updatedAt, priority (LOW to "
					+ "URGENT), status (OPEN to CLOSED), number, firstResponseDueAt, resolutionDueAt", example = "priority,desc")
			@RequestParam(required = false) String sort, @AuthenticationPrincipal Jwt jwt,
			HttpServletRequest request) {
		SingleParameters.check(request, "categoryId", "assigneeId", "unassigned", "customerId", "breached", "q",
				"createdFrom", "createdTo", "page", "size", "sort");
		TicketFilter filter = new TicketFilter(TicketFilter.withoutNulls(status), TicketFilter.withoutNulls(priority),
				categoryId, assigneeId, unassigned, customerId, breached, q, createdFrom, createdTo);
		return ticketService.list(CurrentUser.id(jwt), filter,
				PageRequests.of(page, size, sort, TicketSorting.SORTABLE_FIELDS, TicketSorting.DEFAULT_SORT));
	}

}
