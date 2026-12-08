package io.github.viveksadhu9725.helpdesk.notification;

import java.time.Clock;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.viveksadhu9725.helpdesk.common.error.NotFoundException;
import io.github.viveksadhu9725.helpdesk.common.error.UnauthorizedException;
import io.github.viveksadhu9725.helpdesk.common.web.PageResponse;
import io.github.viveksadhu9725.helpdesk.notification.dto.NotificationResponse;
import io.github.viveksadhu9725.helpdesk.notification.dto.UnreadCountResponse;
import io.github.viveksadhu9725.helpdesk.user.UserAccess;

/**
 * What a user does with their own notifications. Every method throws {@link UnauthorizedException} when
 * the caller no longer exists or is disabled.
 */
@Service
public class NotificationService {

	static final String NOT_FOUND = "Notification not found";

	private final NotificationRepository notifications;

	private final UserAccess userAccess;

	private final Clock clock;

	public NotificationService(NotificationRepository notifications, UserAccess userAccess, Clock clock) {
		this.notifications = notifications;
		this.userAccess = userAccess;
		this.clock = clock;
	}

	/** @param unreadOnly false for all of them */
	@Transactional(readOnly = true)
	public PageResponse<NotificationResponse> list(long userId, boolean unreadOnly, Pageable pageable) {
		userAccess.requireActiveUser(userId);
		Page<Notification> page = unreadOnly ? notifications.findByUserIdAndReadAtIsNull(userId, pageable)
				: notifications.findByUserId(userId, pageable);
		return PageResponse.from(page, NotificationMapper::toResponse);
	}

	@Transactional(readOnly = true)
	public UnreadCountResponse unreadCount(long userId) {
		userAccess.requireActiveUser(userId);
		return new UnreadCountResponse(notifications.countByUserIdAndReadAtIsNull(userId));
	}

	/**
	 * Marks one as read. Doing it again changes nothing.
	 *
	 * @throws NotFoundException if there is no such notification, or it is somebody else's
	 */
	@Transactional
	public void markRead(long userId, long id) {
		userAccess.requireActiveUser(userId);
		if (notifications.markRead(id, userId, clock.instant()) == 0 && !notifications.existsByIdAndUserId(id, userId)) {
			throw new NotFoundException(NOT_FOUND);
		}
	}

	@Transactional
	public void markAllRead(long userId) {
		userAccess.requireActiveUser(userId);
		notifications.markAllRead(userId, clock.instant());
	}

}
