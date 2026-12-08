package io.github.viveksadhu9725.helpdesk.notification.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/** For the number on the bell. */
public record UnreadCountResponse(@Schema(example = "3") long unreadCount) {
}
