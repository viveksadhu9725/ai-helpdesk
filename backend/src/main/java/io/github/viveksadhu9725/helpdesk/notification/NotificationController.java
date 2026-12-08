package io.github.viveksadhu9725.helpdesk.notification;

import java.util.Set;

import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import io.github.viveksadhu9725.helpdesk.common.security.CurrentUser;
import io.github.viveksadhu9725.helpdesk.common.web.PageRequests;
import io.github.viveksadhu9725.helpdesk.common.web.PageResponse;
import io.github.viveksadhu9725.helpdesk.common.web.SingleParameters;
import io.github.viveksadhu9725.helpdesk.notification.dto.NotificationResponse;
import io.github.viveksadhu9725.helpdesk.notification.dto.UnreadCountResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;

/** The signed-in user's own notifications. Nobody can ask for somebody else's. */
@RestController
@RequestMapping("/api/v1/notifications")
@Tag(name = "Notifications", description = "What happened to the tickets you are involved in")
@ApiResponse(responseCode = "401",
		description = "Missing, invalid or expired access token, or the account was disabled (UNAUTHORIZED)",
		content = @Content(mediaType = NotificationController.PROBLEM_JSON,
				schema = @Schema(implementation = ProblemDetail.class)))
public class NotificationController {

	static final String PROBLEM_JSON = MediaType.APPLICATION_PROBLEM_JSON_VALUE;

	private static final Sort NEWEST_FIRST = Sort.by("createdAt").descending();

	private final NotificationService notificationService;

	public NotificationController(NotificationService notificationService) {
		this.notificationService = notificationService;
	}

	@GetMapping
	@Operation(summary = "List your notifications", description = "Newest first.")
	@ApiResponse(responseCode = "200", description = "One page of notifications")
	@ApiResponse(responseCode = "400", description = "Invalid page, size or unread (VALIDATION_FAILED)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	public PageResponse<NotificationResponse> list(
			@Parameter(description = "true for the unread ones only, false for all")
			@RequestParam(defaultValue = "false") boolean unread,
			@Parameter(description = "Page number, starting at 0") @RequestParam(defaultValue = "0") int page,
			@Parameter(description = "Page size, 1 to " + PageRequests.MAX_SIZE + "; larger values are capped")
			@RequestParam(defaultValue = "" + PageRequests.DEFAULT_SIZE) int size, @AuthenticationPrincipal Jwt jwt,
			HttpServletRequest request) {
		SingleParameters.check(request, "unread", "page", "size");
		return notificationService.list(CurrentUser.id(jwt), unread,
				PageRequests.of(page, size, null, Set.of(), NEWEST_FIRST));
	}

	@GetMapping("/unread-count")
	@Operation(summary = "Count your unread notifications", description = "For the number on the bell. Cheap enough "
			+ "to ask for every 30 seconds.")
	@ApiResponse(responseCode = "200", description = "The number of unread notifications")
	public UnreadCountResponse unreadCount(@AuthenticationPrincipal Jwt jwt) {
		return notificationService.unreadCount(CurrentUser.id(jwt));
	}

	@PostMapping("/{id}/read")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	@Operation(summary = "Mark a notification as read", description = "Doing it again changes nothing.")
	@ApiResponse(responseCode = "204", description = "It is read")
	@ApiResponse(responseCode = "404", description = "No such notification, or it is somebody else's (NOT_FOUND)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	public void markRead(@PathVariable long id, @AuthenticationPrincipal Jwt jwt) {
		notificationService.markRead(CurrentUser.id(jwt), id);
	}

	@PostMapping("/read-all")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	@Operation(summary = "Mark all your notifications as read", description = "Doing it again changes nothing.")
	@ApiResponse(responseCode = "204", description = "All of them are read")
	public void markAllRead(@AuthenticationPrincipal Jwt jwt) {
		notificationService.markAllRead(CurrentUser.id(jwt));
	}

}
