package io.github.viveksadhu9725.helpdesk.notification;

import io.github.viveksadhu9725.helpdesk.notification.dto.NotificationResponse;

final class NotificationMapper {

	private NotificationMapper() {
	}

	static NotificationResponse toResponse(Notification notification) {
		return new NotificationResponse(notification.getId(), notification.getType(), notification.getMessage(),
				notification.getTicketId(), notification.getReadAt(), notification.getCreatedAt());
	}

}
