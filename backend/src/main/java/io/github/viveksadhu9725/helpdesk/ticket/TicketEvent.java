package io.github.viveksadhu9725.helpdesk.ticket;

import java.time.Instant;

import org.hibernate.annotations.Immutable;

import io.github.viveksadhu9725.helpdesk.user.Role;
import io.github.viveksadhu9725.helpdesk.user.User;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

/** One entry in the history of a ticket. Only for reading; {@link TicketEventRecorder} writes them. */
@Entity
@Immutable
@Table(name = "ticket_events")
public class TicketEvent {

	@Id
	private Long id;

	@Column(name = "ticket_id", nullable = false)
	private Long ticketId;

	/** Null for the system. */
	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "actor_id")
	private User actor;

	/** The actor's role at the time. Their current role can be a different one. */
	@Enumerated(EnumType.STRING)
	@Column(name = "actor_role", length = 20)
	private Role actorRole;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 30)
	private TicketEventType type;

	@Column(name = "old_value", length = 200)
	private String oldValue;

	@Column(name = "new_value", length = 200)
	private String newValue;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	/** For JPA only. */
	protected TicketEvent() {
	}

	public Long getId() {
		return id;
	}

	public User getActor() {
		return actor;
	}

	public Role getActorRole() {
		return actorRole;
	}

	public TicketEventType getType() {
		return type;
	}

	public String getOldValue() {
		return oldValue;
	}

	public String getNewValue() {
		return newValue;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}

}
