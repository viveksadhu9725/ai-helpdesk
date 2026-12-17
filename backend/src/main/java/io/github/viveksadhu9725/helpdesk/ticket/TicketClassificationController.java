package io.github.viveksadhu9725.helpdesk.ticket;

import org.springframework.http.ProblemDetail;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.github.viveksadhu9725.helpdesk.common.security.CurrentUser;
import io.github.viveksadhu9725.helpdesk.ticket.dto.AiClassificationResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * The AI's suggested category and priority for a ticket, and an agent's decision about it. Who may
 * read and decide is settled in the service, like everywhere else.
 */
@RestController
@RequestMapping("/api/v1/tickets/{ticketId}/ai/classification")
@Tag(name = "AI", description = "What the AI suggests about a ticket, and what the team does with it")
@ApiResponse(responseCode = "401",
		description = "Missing, invalid or expired access token, or the account was disabled (UNAUTHORIZED)",
		content = @Content(mediaType = TicketController.PROBLEM_JSON,
				schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "403", description = "The caller is a customer, including on their own ticket (FORBIDDEN)",
		content = @Content(mediaType = TicketController.PROBLEM_JSON,
				schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "404", description = "No such ticket (NOT_FOUND)",
		content = @Content(mediaType = TicketController.PROBLEM_JSON,
				schema = @Schema(implementation = ProblemDetail.class)))
public class TicketClassificationController {

	private final TicketClassificationService classification;

	public TicketClassificationController(TicketClassificationService classification) {
		this.classification = classification;
	}

	@GetMapping
	@Operation(summary = "Read the AI's suggestion for a ticket",
			description = "A new ticket is sent to the AI shortly after it is created, so a suggestion usually "
					+ "appears within a few seconds. `NONE` is a normal answer and not an error: it means nobody "
					+ "has asked the AI about this ticket, which is every ticket on a deployment running without "
					+ "an AI service.")
	@ApiResponse(responseCode = "200", description = "The suggestion, or the fact that there is none")
	public AiClassificationResponse get(@PathVariable long ticketId, @AuthenticationPrincipal Jwt jwt) {
		return classification.get(CurrentUser.id(jwt), ticketId);
	}

	@PostMapping("/accept")
	@Operation(summary = "Accept the AI's suggestion",
			description = "Puts the suggested category and priority on the ticket as your own decision, and "
					+ "writes both changes into its history with you as the actor. A new priority also means new "
					+ "SLA due times, counted from when the ticket was created.")
	@ApiResponse(responseCode = "200", description = "The suggestion, now ACCEPTED")
	@ApiResponse(responseCode = "409",
			description = "There is no suggestion waiting for a decision, the ticket is closed, or the suggested "
					+ "category has been switched off since (CONFLICT)",
			content = @Content(mediaType = TicketController.PROBLEM_JSON,
					schema = @Schema(implementation = ProblemDetail.class)))
	public AiClassificationResponse accept(@PathVariable long ticketId, @AuthenticationPrincipal Jwt jwt) {
		return classification.accept(CurrentUser.id(jwt), ticketId);
	}

	@PostMapping("/reject")
	@Operation(summary = "Reject the AI's suggestion",
			description = "Leaves the ticket exactly as it is. What was suggested is kept, so the ticket can "
					+ "still show what was turned down and the share of suggestions the team takes can be counted.")
	@ApiResponse(responseCode = "200", description = "The suggestion, now REJECTED")
	@ApiResponse(responseCode = "409", description = "There is no suggestion waiting for a decision, or the ticket "
			+ "is closed (CONFLICT)",
			content = @Content(mediaType = TicketController.PROBLEM_JSON,
					schema = @Schema(implementation = ProblemDetail.class)))
	public AiClassificationResponse reject(@PathVariable long ticketId, @AuthenticationPrincipal Jwt jwt) {
		return classification.reject(CurrentUser.id(jwt), ticketId);
	}

}
