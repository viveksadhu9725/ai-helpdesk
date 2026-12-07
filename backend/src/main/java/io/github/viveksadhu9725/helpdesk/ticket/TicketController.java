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
import io.github.viveksadhu9725.helpdesk.common.web.SingleParameters;
import io.github.viveksadhu9725.helpdesk.sla.Priority;
import io.github.viveksadhu9725.helpdesk.ticket.dto.AssignTicketRequest;
import io.github.viveksadhu9725.helpdesk.ticket.dto.ChangeStatusRequest;
import io.github.viveksadhu9725.helpdesk.ticket.dto.CreateTicketRequest;
import io.github.viveksadhu9725.helpdesk.ticket.dto.EscalateTicketRequest;
import io.github.viveksadhu9725.helpdesk.ticket.dto.TicketResponse;
import io.github.viveksadhu9725.helpdesk.ticket.dto.UpdateTicketRequest;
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

	@PatchMapping("/{id}")
	@Operation(summary = "Change a ticket", description = "Missing fields stay as they are. The customer edits title "
			+ "and description while the ticket is OPEN; agents and admins change priority and category until it is "
			+ "CLOSED. `version` must be the one you last read.")
	@ApiResponse(responseCode = "200", description = "The changed ticket")
	@ApiResponse(responseCode = "400", description = "Invalid fields, or fields the caller may not change (VALIDATION_FAILED)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "404", description = "No such ticket, or it belongs to another customer (NOT_FOUND)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "409", description = "The ticket has changed since that version, or its status no longer "
			+ "allows the change (CONFLICT)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	public TicketResponse update(@PathVariable long id, @Valid @RequestBody UpdateTicketRequest request,
			@AuthenticationPrincipal Jwt jwt) {
		return ticketService.update(CurrentUser.id(jwt), id, request);
	}

	@PostMapping("/{id}/status")
	@Operation(summary = "Move a ticket to another status", description = "Agents and admins: OPEN to IN_PROGRESS "
			+ "(assigns the caller if nobody is assigned), IN_PROGRESS to WAITING_ON_CUSTOMER and back, both to "
			+ "RESOLVED, and RESOLVED back to IN_PROGRESS. The customer: OPEN or RESOLVED to CLOSED, and for some days "
			+ "RESOLVED back to IN_PROGRESS. Admins can close OPEN and RESOLVED tickets too. A `note` is saved as a "
			+ "comment together with the new status.")
	@ApiResponse(responseCode = "200", description = "The changed ticket")
	@ApiResponse(responseCode = "400", description = "Missing or unknown status, invalid note, or a customer asks for an "
			+ "internal note (VALIDATION_FAILED)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "404", description = "No such ticket, or it belongs to another customer (NOT_FOUND)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "409", description = "The workflow does not allow this move; the message says what is "
			+ "allowed (INVALID_STATUS_TRANSITION). Or someone else changed the ticket at the same moment (CONFLICT)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	public TicketResponse changeStatus(@PathVariable long id, @Valid @RequestBody ChangeStatusRequest request,
			@AuthenticationPrincipal Jwt jwt) {
		return ticketService.changeStatus(CurrentUser.id(jwt), id, request);
	}

	@PostMapping("/{id}/assign")
	@Operation(summary = "Assign or unassign a ticket", description = "Agents take a free ticket for themselves or "
			+ "give back their own. Admins assign any active agent or admin. `assigneeId: null` unassigns.")
	@ApiResponse(responseCode = "200", description = "The ticket with its assignee")
	@ApiResponse(responseCode = "400", description = "assigneeId is missing or not an active agent or admin (VALIDATION_FAILED)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "403", description = "A customer, or an agent assigning or unassigning someone else (FORBIDDEN)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "404", description = "No such ticket, or it belongs to another customer (NOT_FOUND)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "409", description = "The ticket is closed, already taken, or has changed meanwhile (CONFLICT)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	public TicketResponse assign(@PathVariable long id, @Valid @RequestBody AssignTicketRequest request,
			@AuthenticationPrincipal Jwt jwt) {
		return ticketService.assign(CurrentUser.id(jwt), id, request);
	}

	@PostMapping("/{id}/escalate")
	@Operation(summary = "Escalate a ticket", description = "For the customer, once per ticket, until it is resolved: "
			+ "raises the priority by one level and sets the due times of that priority. URGENT tickets stay as they are.")
	@ApiResponse(responseCode = "200", description = "The escalated ticket")
	@ApiResponse(responseCode = "400", description = "Missing, too short or too long reason (VALIDATION_FAILED)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "403", description = "Agents and admins can't escalate (FORBIDDEN)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "404", description = "No such ticket, or it belongs to another customer (NOT_FOUND)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "409", description = "Already escalated, resolved or closed, or changed at the same moment (CONFLICT)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	public TicketResponse escalate(@PathVariable long id, @Valid @RequestBody EscalateTicketRequest request,
			@AuthenticationPrincipal Jwt jwt) {
		return ticketService.escalate(CurrentUser.id(jwt), id, request);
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
