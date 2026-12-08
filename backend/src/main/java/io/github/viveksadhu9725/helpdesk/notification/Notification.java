package io.github.viveksadhu9725.helpdesk.notification;

import java.time.Instant;

import org.hibernate.annotations.Immutable;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * Something a person was told. Only for reading: {@link NotificationWriter} saves them, and queries in
 * {@link NotificationRepository} mark them as read.
 */
@Entity
@Immutable
@Table(name = "notifications")
public class Notification {

	@Id
	private Long id;

	@Column(name = "user_id", nullable = false)
	private Long userId;

	/** Null when it is not about a ticket. */
	@Column(name = "ticket_id")
	private Long ticketId;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 30)
	private NotificationType type;

	@Column(nullable = false, length = 300)
	private String message;

	@Column(name = "read_at")
	private Instant readAt;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	/** For JPA only. */
	protected Notification() {
	}

	public Long getId() {
		return id;
	}

	public Long getTicketId() {
		return ticketId;
	}

	public NotificationType getType() {
		return type;
	}

	public String getMessage() {
		return message;
	}

	/** Null while it is unread. */
	public Instant getReadAt() {
		return readAt;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}

}
