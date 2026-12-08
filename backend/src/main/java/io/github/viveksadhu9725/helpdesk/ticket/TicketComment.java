package io.github.viveksadhu9725.helpdesk.ticket;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

import io.github.viveksadhu9725.helpdesk.user.Role;
import io.github.viveksadhu9725.helpdesk.user.User;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

/**
 * A message on a ticket, or an internal note of the team. Never changes once it is written. Saving one
 * also adds it to the ticket's history.
 */
@Entity
@Table(name = "ticket_comments")
@EntityListeners(TicketChangePublisher.class)
public class TicketComment implements TicketChangeSource {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "ticket_id", nullable = false, updatable = false)
	private Ticket ticket;

	/** Null when the application itself wrote it, like {@link #authorRole}. */
	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "author_id", updatable = false)
	private User author;

	/** The author's role when they wrote this. Their current role can be a different one. */
	@Enumerated(EnumType.STRING)
	@Column(name = "author_role", updatable = false, length = 20)
	private Role authorRole;

	@Column(nullable = false, updatable = false, length = 5000)
	private String body;

	@Column(nullable = false, updatable = false)
	private boolean internal;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, updatable = false, length = 20)
	private CommentSource source = CommentSource.HUMAN;

	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;

	/** For JPA only. */
	protected TicketComment() {
	}

	/**
	 * @param body must already be trimmed
	 * @param internal only for agents and admins; the database refuses it for a customer
	 */
	TicketComment(Ticket ticket, User author, String body, boolean internal, Instant createdAt) {
		this.ticket = Objects.requireNonNull(ticket, "ticket must not be null");
		this.author = Objects.requireNonNull(author, "author must not be null");
		this.authorRole = author.getRole();
		this.body = Objects.requireNonNull(body, "body must not be null");
		this.internal = internal;
		this.createdAt = Objects.requireNonNull(createdAt, "createdAt must not be null");
	}

	private TicketComment(Ticket ticket, String body, Instant createdAt) {
		this.ticket = Objects.requireNonNull(ticket, "ticket must not be null");
		this.body = Objects.requireNonNull(body, "body must not be null");
		this.source = CommentSource.SYSTEM;
		this.createdAt = Objects.requireNonNull(createdAt, "createdAt must not be null");
	}

	/** A public comment of the application itself. */
	static TicketComment bySystem(Ticket ticket, String body, Instant createdAt) {
		return new TicketComment(ticket, body, createdAt);
	}

	/** Called once, after the insert: a comment is never updated. */
	@Override
	public List<TicketChange> takeChanges() {
		return List.of(TicketChange
			.of(TicketEventType.COMMENTED, author, null, internal ? TicketChange.INTERNAL : TicketChange.PUBLIC, createdAt)
			.on(ticket));
	}

	public Long getId() {
		return id;
	}

	/** Null when the application itself wrote it. */
	public User getAuthor() {
		return author;
	}

	public Role getAuthorRole() {
		return authorRole;
	}

	public String getBody() {
		return body;
	}

	public boolean isInternal() {
		return internal;
	}

	public CommentSource getSource() {
		return source;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}

	/** Two comments are equal when they are the same database row (see {@link User#equals}). */
	@Override
	public boolean equals(Object other) {
		return this == other || (other instanceof TicketComment that && id != null && id.equals(that.getId()));
	}

	/** Constant on purpose: the id is only assigned on insert (see {@link User#hashCode}). */
	@Override
	public int hashCode() {
		return TicketComment.class.hashCode();
	}

	/** Leaves out the text, so a comment can be logged safely. */
	@Override
	public String toString() {
		return "TicketComment[id=" + id + ", internal=" + internal + "]";
	}

}
