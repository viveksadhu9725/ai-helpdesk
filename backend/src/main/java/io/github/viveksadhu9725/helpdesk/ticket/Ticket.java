package io.github.viveksadhu9725.helpdesk.ticket;

import java.time.Instant;
import java.util.Objects;

import org.hibernate.annotations.Formula;
import org.hibernate.annotations.Generated;
import org.hibernate.annotations.OptimisticLock;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import io.github.viveksadhu9725.helpdesk.category.Category;
import io.github.viveksadhu9725.helpdesk.sla.Priority;
import io.github.viveksadhu9725.helpdesk.sla.SlaDueTimes;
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
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

/**
 * A customer's request for help.
 *
 * <p>Does not extend {@code AuditedEntity}: the due times are counted from {@code createdAt}, so
 * the creation time must be known before the ticket is saved, while auditing only sets it during
 * the save.
 *
 * <p>The table also has columns for duplicates and AI suggestions (migration V8). They are not
 * mapped until a feature uses them.
 */
@Entity
@Table(name = "tickets")
@EntityListeners(AuditingEntityListener.class)
public class Ticket {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	/**
	 * {@code HD-<id>}, computed by the database; Hibernate reads it back with the insert.
	 * {@code @Generated} only covers inserts, so {@code updatable = false} is needed as well:
	 * PostgreSQL refuses any update that sets a generated column.
	 */
	@Generated
	@Column(nullable = false, insertable = false, updatable = false, length = 30)
	private String number;

	@Column(nullable = false, length = 150)
	private String title;

	@Column(nullable = false, length = 5000)
	private String description;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 20)
	private TicketStatus status = TicketStatus.OPEN;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 10)
	private Priority priority;

	/**
	 * Only for sorting (see {@link TicketSorting}). The column holds the name, and by name HIGH
	 * would come before LOW. Must follow the order of {@link Priority}.
	 */
	@Formula("case priority when 'LOW' then 0 when 'MEDIUM' then 1 when 'HIGH' then 2 when 'URGENT' then 3 end")
	private int priorityRank;

	/** Only for sorting, like {@link #priorityRank}. Must follow the order of {@link TicketStatus}. */
	@Formula("case status when 'OPEN' then 0 when 'IN_PROGRESS' then 1 when 'WAITING_ON_CUSTOMER' then 2 "
			+ "when 'RESOLVED' then 3 when 'CLOSED' then 4 end")
	private int statusRank;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "category_id")
	private Category category;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "customer_id", nullable = false, updatable = false)
	private User customer;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "assignee_id")
	private User assignee;

	@Column(name = "first_response_due_at", nullable = false)
	private Instant firstResponseDueAt;

	@Column(name = "resolution_due_at", nullable = false)
	private Instant resolutionDueAt;

	@Column(name = "first_responded_at")
	private Instant firstRespondedAt;

	@Column(name = "resolved_at")
	private Instant resolvedAt;

	@Column(name = "closed_at")
	private Instant closedAt;

	@Column(name = "first_response_breached", nullable = false)
	private boolean firstResponseBreached;

	@Column(name = "resolution_breached", nullable = false)
	private boolean resolutionBreached;

	@Column(name = "escalated_at")
	private Instant escalatedAt;

	@Column(name = "escalation_reason", length = 500)
	private String escalationReason;

	@Version
	@Column(nullable = false)
	private long version;

	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;

	/**
	 * Alone it does not raise the version: a plain comment only changes this, and must not make the
	 * change somebody is preparing with the current version fail.
	 */
	@OptimisticLock(excluded = true)
	@LastModifiedDate
	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	/** For JPA only. */
	protected Ticket() {
	}

	/**
	 * Creates an open, unassigned ticket. Title and description must already be trimmed.
	 *
	 * @param category may be null
	 * @param customer who the ticket belongs to
	 * @param dueTimes counted from {@code createdAt}
	 */
	public Ticket(String title, String description, Priority priority, Category category, User customer,
			Instant createdAt, SlaDueTimes dueTimes) {
		this.title = Objects.requireNonNull(title, "title must not be null");
		this.description = Objects.requireNonNull(description, "description must not be null");
		this.priority = Objects.requireNonNull(priority, "priority must not be null");
		this.category = category;
		this.customer = Objects.requireNonNull(customer, "customer must not be null");
		this.createdAt = Objects.requireNonNull(createdAt, "createdAt must not be null");
		this.firstResponseDueAt = dueTimes.firstResponseDueAt();
		this.resolutionDueAt = dueTimes.resolutionDueAt();
	}

	/**
	 * Auditing (which runs just before this) stamps {@code updatedAt} with the time of the insert,
	 * a moment after {@code createdAt}. A new ticket should show the same time in both.
	 */
	@PrePersist
	void startUnchanged() {
		this.updatedAt = this.createdAt;
	}

	/**
	 * Takes one step of the workflow, with its side effects. Whether the actor may take it was
	 * decided by {@link TicketStateMachine#require}.
	 *
	 * @param actor null when the application itself takes the step
	 */
	void apply(TicketTransition step, User actor, Instant now) {
		if (step.from() != status) {
			throw new IllegalStateException("A step from " + step.from() + " does not fit " + this);
		}
		for (TicketTransition.Effect effect : step.effects()) {
			switch (effect) {
				case ASSIGN_ACTOR_IF_UNASSIGNED -> this.assignee = assignee == null ? actor : assignee;
				case SET_RESOLVED_AT -> this.resolvedAt = now;
				case REOPEN -> this.resolvedAt = null;
				case SET_CLOSED_AT -> this.closedAt = now;
			}
		}
		this.status = step.to();
	}

	/**
	 * The one place that decides what counts as the first response: the first reaction by an agent
	 * or admin. Call it for status changes and public comments, whoever made them; reactions by
	 * customers and later ones change nothing.
	 */
	void recordResponse(User by, Instant now) {
		if (firstRespondedAt == null && by.getRole().isStaff()) {
			this.firstRespondedAt = now;
		}
	}

	/** Counts as updated, for changes that are not in this row, such as a comment. */
	void touch(Instant now) {
		this.updatedAt = now;
	}

	/** @param assignee null to unassign */
	void assignTo(User assignee) {
		this.assignee = assignee;
	}

	void changeTitle(String title) {
		this.title = Objects.requireNonNull(title, "title must not be null");
	}

	void changeDescription(String description) {
		this.description = Objects.requireNonNull(description, "description must not be null");
	}

	void changeCategory(Category category) {
		this.category = Objects.requireNonNull(category, "category must not be null");
	}

	/**
	 * Sets the priority and the due times that go with it. A breach mark is removed only when its new
	 * due time is still ahead: the deadline it stood for no longer counts. This never sets a mark;
	 * finding missed deadlines is a job of its own.
	 *
	 * @param dueTimes of the new priority, counted from {@code createdAt}
	 */
	void changePriority(Priority priority, SlaDueTimes dueTimes, Instant now) {
		this.priority = Objects.requireNonNull(priority, "priority must not be null");
		this.firstResponseDueAt = dueTimes.firstResponseDueAt();
		this.resolutionDueAt = dueTimes.resolutionDueAt();
		this.firstResponseBreached = firstResponseBreached && !firstResponseDueAt.isAfter(now);
		this.resolutionBreached = resolutionBreached && !resolutionDueAt.isAfter(now);
	}

	/** Remembers when and why the customer escalated. The caller raises the priority. */
	void markEscalated(String reason, Instant now) {
		this.escalatedAt = now;
		this.escalationReason = reason;
	}

	public Long getId() {
		return id;
	}

	public String getNumber() {
		return number;
	}

	public String getTitle() {
		return title;
	}

	public String getDescription() {
		return description;
	}

	public TicketStatus getStatus() {
		return status;
	}

	public Priority getPriority() {
		return priority;
	}

	public Category getCategory() {
		return category;
	}

	public User getCustomer() {
		return customer;
	}

	public User getAssignee() {
		return assignee;
	}

	public Instant getFirstResponseDueAt() {
		return firstResponseDueAt;
	}

	public Instant getResolutionDueAt() {
		return resolutionDueAt;
	}

	public Instant getFirstRespondedAt() {
		return firstRespondedAt;
	}

	public Instant getResolvedAt() {
		return resolvedAt;
	}

	public Instant getClosedAt() {
		return closedAt;
	}

	public boolean isFirstResponseBreached() {
		return firstResponseBreached;
	}

	public boolean isResolutionBreached() {
		return resolutionBreached;
	}

	public Instant getEscalatedAt() {
		return escalatedAt;
	}

	public String getEscalationReason() {
		return escalationReason;
	}

	public long getVersion() {
		return version;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}

	public Instant getUpdatedAt() {
		return updatedAt;
	}

	/** Two tickets are equal when they are the same database row (see {@link User#equals}). */
	@Override
	public boolean equals(Object other) {
		return this == other || (other instanceof Ticket that && id != null && id.equals(that.getId()));
	}

	/** Constant on purpose: the id is only assigned on insert (see {@link User#hashCode}). */
	@Override
	public int hashCode() {
		return Ticket.class.hashCode();
	}

	/** Leaves out the customer's own words, so a ticket can be logged safely. */
	@Override
	public String toString() {
		return "Ticket[id=" + id + ", number=" + number + ", status=" + status + ", priority=" + priority + "]";
	}

}
