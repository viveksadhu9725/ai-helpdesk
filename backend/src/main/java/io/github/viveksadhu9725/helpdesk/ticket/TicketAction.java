package io.github.viveksadhu9725.helpdesk.ticket;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.stream.Stream;

import io.github.viveksadhu9725.helpdesk.sla.Priority;
import io.github.viveksadhu9725.helpdesk.user.Role;

/**
 * Everything one transaction did to one ticket, as a Spring event for other packages. Resolving a ticket
 * with a note is two changes, but one thing that somebody did.
 *
 * <p>Listen with {@code @TransactionalEventListener} in its phase {@code AFTER_COMMIT}. The event is
 * published with the first change, so that Spring can wait for the commit, and is complete only then.
 */
public final class TicketAction {

	private final long ticketId;

	private final List<TicketChange> changes = new ArrayList<>();

	TicketAction(long ticketId) {
		this.ticketId = ticketId;
	}

	void add(TicketChange change) {
		changes.add(change);
	}

	public long ticketId() {
		return ticketId;
	}

	/** When it happened, by the application's clock. */
	public Instant at() {
		return changes.getFirst().at();
	}

	/**
	 * Who did it; null when nobody did, as in a job. A change without an actor can still be the work of
	 * somebody: a late answer also marks the missed deadline.
	 */
	public Long actorId() {
		return changes.stream().map(TicketChange::actorId).filter(Objects::nonNull).findFirst().orElse(null);
	}

	/** Who has the ticket now; null for nobody. */
	public Long assigneeId() {
		return changes.getLast().assigneeId();
	}

	/**
	 * Whether this is a ticket that has just been raised, rather than a change to one that already
	 * existed. A ticket is created exactly once, so anything that only makes sense for a new ticket -
	 * asking the AI what it is about, for one - can hang off this and cannot start itself again as a
	 * reaction to its own work.
	 */
	public boolean isCreated() {
		return any(TicketEventType.CREATED, change -> true);
	}

	/** Whether the ticket was given to the current assignee just now. */
	public boolean isAssigned() {
		return assigneeId() != null && any(TicketEventType.ASSIGNED, change -> true);
	}

	/** Where the ticket was moved to; empty if its status is the same. */
	public Optional<TicketStatus> newStatus() {
		return of(TicketEventType.STATUS_CHANGED).map(change -> TicketStatus.valueOf(change.newValue()))
			.reduce((earlier, later) -> later);
	}

	public boolean isReopened() {
		return any(TicketEventType.STATUS_CHANGED, change -> TicketStatus.RESOLVED.name().equals(change.oldValue())
				&& TicketStatus.IN_PROGRESS.name().equals(change.newValue()));
	}

	/** Whether a customer wrote a comment. */
	public boolean hasCustomerReply() {
		return any(TicketEventType.COMMENTED, change -> change.actorRole() == Role.CUSTOMER);
	}

	/** Whether an agent or admin wrote a comment the customer can read. */
	public boolean hasTeamReply() {
		return any(TicketEventType.COMMENTED, change -> change.actorRole() != null && change.actorRole().isStaff()
				&& TicketChange.PUBLIC.equals(change.newValue()));
	}

	public boolean hasInternalNote() {
		return any(TicketEventType.COMMENTED, change -> TicketChange.INTERNAL.equals(change.newValue()));
	}

	public boolean isEscalatedByCustomer() {
		return any(TicketEventType.ESCALATED, change -> change.actorId() != null);
	}

	/** The new priority if the system raised it after a missed deadline. */
	public Optional<Priority> priorityRaisedBySystem() {
		if (!any(TicketEventType.ESCALATED, change -> change.actorId() == null)) {
			return Optional.empty();
		}
		return of(TicketEventType.PRIORITY_CHANGED)
			.map(change -> Priority.valueOf(change.newValue()))
			.reduce((earlier, later) -> later);
	}

	/** The deadlines that were marked as missed just now. */
	public List<SlaDeadline> missedDeadlines() {
		return of(TicketEventType.SLA_BREACHED).map(change -> SlaDeadline.valueOf(change.newValue())).toList();
	}

	private boolean any(TicketEventType type, Predicate<TicketChange> condition) {
		return of(type).anyMatch(condition);
	}

	private Stream<TicketChange> of(TicketEventType type) {
		return changes.stream().filter(change -> change.type() == type);
	}

	@Override
	public String toString() {
		return "TicketAction[ticketId=" + ticketId + ", changes=" + changes.stream().map(TicketChange::type).toList()
				+ "]";
	}

}
