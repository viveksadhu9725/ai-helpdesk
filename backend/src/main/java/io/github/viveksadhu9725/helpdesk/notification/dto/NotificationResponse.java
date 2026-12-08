package io.github.viveksadhu9725.helpdesk.notification.dto;

import java.time.Instant;

import io.github.viveksadhu9725.helpdesk.notification.NotificationType;
import io.swagger.v3.oas.annotations.media.Schema;

/** Something the user was told. */
public record NotificationResponse(
		@Schema(example = "301") Long id,

		@Schema(example = "TEAM_REPLIED") NotificationType type,

		@Schema(example = "Ravi Kumar replied to your ticket HD-1042.", description = "Ready to show, on one line")
		String message,

		@Schema(example = "1042", nullable = true, description = "The ticket it is about")
		Long ticketId,

		@Schema(nullable = true, description = "Null while it is unread")
		Instant readAt,

		@Schema(example = "2026-12-08T10:15:30.123456Z", description = "When it happened")
		Instant createdAt) {
}
