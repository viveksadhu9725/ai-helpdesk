package io.github.viveksadhu9725.helpdesk.ticket;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.hibernate.annotations.Formula;
import org.hibernate.annotations.Generated;
import org.hibernate.annotations.OptimisticLock;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import io.github.viveksadhu9725.helpdesk.category.Category;
import io.github.viveksadhu9725.helpdesk.sla.Priority;
import io.github.viveksadhu9725.helpdesk.sla.SlaCalculator;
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
import jakarta.persistence.PostLoad;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import jakarta.persistence.Version;

/**
 * A customer's request for help.
 *
 * <p>Does not extend {@code AuditedEntity}: the due times are counted from {@code createdAt}, so
 * the creation time must be known before the ticket is saved, while auditing only sets it during
 * the save.
 *
 * <p>The table also has a column for duplicates (migration V8), which is not mapped until a feature
 * uses it.
 *
 * <p>Every method that changes something the team should be able to look up later also notes it with
 * {@link #record}. The notes end up in the ticket's history when the ticket is written to the database
 * ({@link TicketChangePublisher}). {@code TicketAuditGuardTest} fails when a method forgets it.
 *
 * <p>Load and change a ticket in the same transaction. Saving one that was changed outside of it fails
 * (see {@link #takeChanges}).
 */
@Entity
@Table(name = "tickets")
@EntityListeners({ AuditingEntityListener.class, TicketChangePublisher.class })
public class Ticket implements TicketChangeSource {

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

	/**
	 * What the AI suggested and what became of it. The five {@code ai_*} columns belong together and
	 * are only ever changed together, by the methods further down.
	 *
	 * <p>None of them raises the version, like {@link #updatedAt} and for the same reason: a suggestion
	 * is something the application noticed about the ticket, not a change somebody made to it. An agent
	 * who opened the ticket a moment before the AI answered must not be told that their edit lost a race
	 * against a robot. Accepting a suggestion does raise the version, because that changes the category
	 * and the priority, which are the ticket itself.
	 */
	@OptimisticLock(excluded = true)
	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "ai_suggested_category_id")
	private Category aiSuggestedCategory;

	/** @see #aiSuggestedCategory */
	@OptimisticLock(excluded = true)
	@Enumerated(EnumType.STRING)
	@Column(name = "ai_suggested_priority", length = 10)
	private Priority aiSuggestedPriority;

	/**
	 * How sure the AI was of the category, from 0 to 1. The column is {@code numeric(4, 3)}, so three
	 * decimal places; {@link #suggestClassification} rounds to them rather than letting the database
	 * refuse the row.
	 *
	 * @see #aiSuggestedCategory
	 */
	@OptimisticLock(excluded = true)
	@Column(name = "ai_confidence", precision = 4, scale = 3)
	private BigDecimal aiConfidence;

	/** When the AI last answered about this ticket, or last tried and failed. @see #aiSuggestedCategory */
	@OptimisticLock(excluded = true)
	@Column(name = "ai_classified_at")
	private Instant aiClassifiedAt;

	/** @see #aiSuggestedCategory */
	@OptimisticLock(excluded = true)
	@Enumerated(EnumType.STRING)
	@Column(name = "ai_suggestion_status", nullable = false, length = 10)
	private AiSuggestionStatus aiSuggestionStatus = AiSuggestionStatus.NONE;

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

	/** What happened since the ticket was last written to the database. */
	@Transient
	private final List<TicketChange> changes = new ArrayList<>();

	/** As they are in the database, to notice a change that was not noted. Null before the first insert. */
	@Transient
	private AuditedValues writtenValues;

	/** For JPA only. */
	protected Ticket() {
	}

	/**
	 * Creates an open, unassigned ticket. Title and description must already be trimmed.
	 *
	 * @param category may be null
	 * @param customer who the ticket belongs to
	 * @param createdBy the customer, or the agent or admin who creates it for them
	 * @param dueTimes counted from {@code createdAt}
	 */
	public Ticket(String title, String description, Priority priority, Category category, User customer,
			User createdBy, Instant createdAt, SlaDueTimes dueTimes) {
		this.title = Objects.requireNonNull(title, "title must not be null");
		this.description = Objects.requireNonNull(description, "description must not be null");
		this.priority = Objects.requireNonNull(priority, "priority must not be null");
		this.category = category;
		this.customer = Objects.requireNonNull(customer, "customer must not be null");
		this.createdAt = Objects.requireNonNull(createdAt, "createdAt must not be null");
		this.firstResponseDueAt = dueTimes.firstResponseDueAt();
		this.resolutionDueAt = dueTimes.resolutionDueAt();
		record(TicketEventType.CREATED, createdBy, null, status.name(), createdAt);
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
		if (!step.to().isActive()) {
			// The last chance: the job only looks at active tickets.
			markIfMissed(SlaDeadline.FIRST_RESPONSE, now);
			markIfMissed(SlaDeadline.RESOLUTION, now);
		}
		this.status = step.to();
		record(TicketEventType.STATUS_CHANGED, actor, step.from().name(), step.to().name(), now);
		for (TicketTransition.Effect effect : step.effects()) {
			switch (effect) {
				case ASSIGN_ACTOR_IF_UNASSIGNED -> {
					if (assignee == null && actor != null) {
						assignTo(actor, actor, now);
					}
				}
				case SET_RESOLVED_AT -> this.resolvedAt = now;
				case REOPEN -> this.resolvedAt = null;
				case SET_CLOSED_AT -> this.closedAt = now;
			}
		}
	}

	/**
	 * The one place that decides what counts as the first response: the first reaction by an agent
	 * or admin. Call it for status changes and public comments, whoever made them; reactions by
	 * customers and later ones change nothing.
	 *
	 * <p>A response that comes too late marks the missed deadline here, because the job only looks at
	 * unanswered tickets. The priority stays: somebody is taking care of the ticket now.
	 */
	void recordResponse(User by, Instant now) {
		if (firstRespondedAt == null && by.getRole().isStaff()) {
			markIfMissed(SlaDeadline.FIRST_RESPONSE, now);
			this.firstRespondedAt = now;
		}
	}

	/** Counts as updated, for changes that are not in this row, such as a comment. */
	void touch(Instant now) {
		this.updatedAt = now;
	}

	/**
	 * The current assignee again changes nothing, like the current value in the methods below.
	 *
	 * @param assignee null to unassign
	 * @param actor null for the system, as in the methods below
	 */
	void assignTo(User assignee, User actor, Instant now) {
		if (Objects.equals(this.assignee, assignee)) {
			return;
		}
		record(TicketEventType.ASSIGNED, actor, describe(this.assignee), describe(assignee), now);
		this.assignee = assignee;
	}

	/** @return which of the two texts are different now */
	List<String> changeText(String title, String description, User actor, Instant now) {
		List<String> changed = new ArrayList<>();
		if (!title.equals(this.title)) {
			this.title = title;
			changed.add("title");
		}
		if (!description.equals(this.description)) {
			this.description = description;
			changed.add("description");
		}
		if (!changed.isEmpty()) {
			record(TicketEventType.FIELDS_CHANGED, actor, null, String.join(", ", changed), now);
		}
		return changed;
	}

	void changeCategory(Category category, User actor, Instant now) {
		if (this.category != null && this.category.getId().equals(category.getId())) {
			return;
		}
		record(TicketEventType.CATEGORY_CHANGED, actor, describe(this.category), describe(category), now);
		this.category = category;
	}

	/**
	 * Sets the priority and the due times that go with it. A breach mark is removed only when its new
	 * due time is still ahead: the deadline it stood for no longer counts. This never sets a mark, see
	 * {@link #markIfMissed}.
	 *
	 * <p>A resolved or closed ticket keeps its due times and marks. They say how it went.
	 *
	 * @param dueTimes of the new priority, counted from {@code createdAt}
	 */
	void changePriority(Priority priority, SlaDueTimes dueTimes, User actor, Instant now) {
		if (priority == this.priority) {
			return;
		}
		record(TicketEventType.PRIORITY_CHANGED, actor, this.priority.name(), priority.name(), now);
		this.priority = priority;
		if (!status.isActive()) {
			return;
		}
		this.firstResponseDueAt = dueTimes.firstResponseDueAt();
		this.resolutionDueAt = dueTimes.resolutionDueAt();
		this.firstResponseBreached = firstResponseBreached && SlaCalculator.isMissed(firstResponseDueAt, now);
		this.resolutionBreached = resolutionBreached && SlaCalculator.isMissed(resolutionDueAt, now);
	}

	/**
	 * Marks a deadline that has passed without a response or a solution. Each one is marked once, and
	 * only while the ticket is active.
	 *
	 * @return whether it was marked now
	 */
	boolean markIfMissed(SlaDeadline deadline, Instant now) {
		boolean missed = status.isActive() && switch (deadline) {
			case FIRST_RESPONSE -> !firstResponseBreached && firstRespondedAt == null
					&& SlaCalculator.isMissed(firstResponseDueAt, now);
			case RESOLUTION -> !resolutionBreached && SlaCalculator.isMissed(resolutionDueAt, now);
		};
		if (missed) {
			switch (deadline) {
				case FIRST_RESPONSE -> this.firstResponseBreached = true;
				case RESOLUTION -> this.resolutionBreached = true;
			}
			record(TicketEventType.SLA_BREACHED, null, null, deadline.name(), now);
		}
		return missed;
	}

	/**
	 * Raises the priority after a missed deadline. Not the customer's escalation, which they can still
	 * use afterwards.
	 *
	 * <p>Never gives more time, not even when the policy of the higher priority was relaxed. Otherwise
	 * the mark would go away, and the ticket would be marked and raised again later.
	 *
	 * @param raised the next level; the current one if there is none
	 * @param dueTimes of the next level, counted from {@code createdAt}
	 * @return false if it has the highest priority already
	 */
	boolean escalateAfterBreach(Priority raised, SlaDueTimes dueTimes, Instant now) {
		if (raised == priority) {
			return false;
		}
		record(TicketEventType.ESCALATED, null, null, null, now);
		changePriority(raised, SlaCalculator.stricter(dueTimes, new SlaDueTimes(firstResponseDueAt, resolutionDueAt)),
				null, now);
		return true;
	}

	/** Remembers when and why the customer escalated. The caller raises the priority. */
	void markEscalated(String reason, User actor, Instant now) {
		this.escalatedAt = now;
		this.escalationReason = reason;
		record(TicketEventType.ESCALATED, actor, null, null, now);
	}

	/**
	 * How sure the AI has to be of its category before the system applies a suggestion with nobody
	 * looking at it. Only used when {@code ai.auto_apply_classification} is switched on.
	 */
	static final BigDecimal CONFIDENT_ENOUGH_TO_APPLY = new BigDecimal("0.85");

	/** Three decimal places, matching {@code numeric(4, 3)}. */
	private static final int CONFIDENCE_SCALE = 3;

	/**
	 * Notes that the AI is being asked about this ticket. Saved and committed before the call goes
	 * out, so that "nobody ever asked" and "asked, and something died in the middle" are different
	 * states rather than the same {@code NONE}.
	 *
	 * <p>Writes no event: this is the application talking to itself, and the ticket's history is for
	 * what happened to the ticket. The answer, when it comes, writes {@code AI_CLASSIFIED}.
	 *
	 * @return false if the AI has already been asked, which is what stops a change the AI itself made
	 * from starting another round
	 */
	boolean startClassifying() {
		if (aiSuggestionStatus != AiSuggestionStatus.NONE) {
			return false;
		}
		this.aiSuggestionStatus = AiSuggestionStatus.PENDING;
		this.aiClassifiedAt = null;
		return true;
	}

	/**
	 * Stores what the AI chose. Changes nothing about the ticket itself: the category and the priority
	 * stay as they are until somebody accepts the suggestion, or until the system applies it because
	 * an admin asked it to.
	 *
	 * @param category the suggested category; null when the AI found none that fits, which is a
	 * legitimate answer
	 * @param priority never null
	 * @param confidence 0 to 1; rounded to three decimal places and brought into range, because the
	 * column refuses anything else and a refused insert would lose the whole suggestion
	 */
	void suggestClassification(Category category, Priority priority, BigDecimal confidence, Instant now) {
		this.aiSuggestedCategory = category;
		this.aiSuggestedPriority = Objects.requireNonNull(priority, "priority must not be null");
		this.aiConfidence = intoRange(confidence);
		this.aiClassifiedAt = now;
		this.aiSuggestionStatus = AiSuggestionStatus.SUGGESTED;
		record(TicketEventType.AI_CLASSIFIED, null, null, describeSuggestion(), now);
	}

	/**
	 * Notes that the AI was asked and could not answer. Nothing else about the ticket changes, and no
	 * event is written: nothing happened to the ticket, and a history full of outages would bury what
	 * people actually did. The log says which ticket it was.
	 */
	void failClassification(Instant now) {
		this.aiSuggestionStatus = AiSuggestionStatus.FAILED;
		this.aiClassifiedAt = now;
	}

	/**
	 * Marks the suggestion as taken. The caller applies the category and the priority first, with
	 * {@link #changeCategory} and {@link #changePriority}, so that those changes are in the history as
	 * themselves.
	 *
	 * @param actor the agent who accepted it; null when the system applied it by itself. Only a person
	 * writes {@code AI_SUGGESTION_ACCEPTED}: it means somebody agreed with the AI, which is what the
	 * acceptance rate is meant to measure, and counting the system's own automatic use of a suggestion
	 * as agreement would make that number say the AI is trusted when all that happened is that a
	 * setting was switched on
	 */
	void acceptSuggestion(User actor, Instant now) {
		this.aiSuggestionStatus = AiSuggestionStatus.ACCEPTED;
		if (actor != null) {
			record(TicketEventType.AI_SUGGESTION_ACCEPTED, actor, null, describeSuggestion(), now);
		}
	}

	/**
	 * Marks the suggestion as turned down, keeping the suggested values. The ticket still shows what
	 * was turned down, and the share of suggestions people take can still be counted - which is the
	 * only way to find out whether the classifier is any good.
	 */
	void rejectSuggestion() {
		this.aiSuggestionStatus = AiSuggestionStatus.REJECTED;
	}

	/** Whether the system may apply this suggestion without anybody looking at it. */
	boolean isConfidentEnoughToApply() {
		return aiConfidence != null && aiConfidence.compareTo(CONFIDENT_ENOUGH_TO_APPLY) >= 0;
	}

	private static BigDecimal intoRange(BigDecimal confidence) {
		Objects.requireNonNull(confidence, "confidence must not be null");
		BigDecimal rounded = confidence.setScale(CONFIDENCE_SCALE, RoundingMode.HALF_UP);
		return rounded.max(BigDecimal.ZERO).min(BigDecimal.ONE);
	}

	/** The suggestion in one line, for the history. Short enough for {@code ticket_events.new_value}. */
	private String describeSuggestion() {
		return (aiSuggestedCategory == null ? "no category" : describe(aiSuggestedCategory)) + ", "
				+ aiSuggestedPriority + ", confidence " + aiConfidence;
	}

	/** The id is only known after the insert, so the ticket is added when the changes are handed over. */
	private void record(TicketEventType type, User actor, String oldValue, String newValue, Instant now) {
		changes.add(TicketChange.of(type, actor, oldValue, newValue, now));
	}

	private static String describe(User user) {
		return user == null ? null : user.getFullName() + " (#" + user.getId() + ")";
	}

	private static String describe(Category category) {
		return category == null ? null : category.getName() + " (#" + category.getId() + ")";
	}

	@PostLoad
	void rememberAuditedValues() {
		this.writtenValues = AuditedValues.of(this);
	}

	/**
	 * Called right after the ticket was written to the database.
	 *
	 * @throws IllegalStateException if something changed and no change was noted, which undoes the whole
	 * transaction. Either a method forgot it, or the ticket was changed outside the transaction it is
	 * saved in: JPA then copies the columns to a new object, but not the notes.
	 */
	@Override
	public List<TicketChange> takeChanges() {
		AuditedValues before = writtenValues;
		rememberAuditedValues();
		if (changes.isEmpty() && before != null && !before.equals(writtenValues)) {
			throw new IllegalStateException(this + " was changed without a note for its history. Load and change it "
					+ "in one transaction, with methods that note what they do.");
		}
		List<TicketChange> taken = changes.stream().map(change -> change.on(this)).toList();
		changes.clear();
		return taken;
	}

	/** What must not change without an event. */
	private record AuditedValues(String title, String description, TicketStatus status, Priority priority,
			Long categoryId, Long assigneeId, boolean firstResponseBreached, boolean resolutionBreached,
			Instant escalatedAt) {

		static AuditedValues of(Ticket ticket) {
			return new AuditedValues(ticket.title, ticket.description, ticket.status, ticket.priority,
					ticket.category == null ? null : ticket.category.getId(),
					ticket.assignee == null ? null : ticket.assignee.getId(), ticket.firstResponseBreached,
					ticket.resolutionBreached, ticket.escalatedAt);
		}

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

	/** The category the AI chose; null when it found none that fits, or when it was never asked. */
	public Category getAiSuggestedCategory() {
		return aiSuggestedCategory;
	}

	public Priority getAiSuggestedPriority() {
		return aiSuggestedPriority;
	}

	/** How sure the AI was of the category, 0 to 1; null when it was never asked. */
	public BigDecimal getAiConfidence() {
		return aiConfidence;
	}

	public Instant getAiClassifiedAt() {
		return aiClassifiedAt;
	}

	public AiSuggestionStatus getAiSuggestionStatus() {
		return aiSuggestionStatus;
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
