package io.github.viveksadhu9725.helpdesk.ticket;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;
import java.util.stream.Stream;

import io.github.viveksadhu9725.helpdesk.category.Category;
import io.github.viveksadhu9725.helpdesk.sla.Priority;
import io.github.viveksadhu9725.helpdesk.sla.SlaDueTimes;
import io.github.viveksadhu9725.helpdesk.user.Role;
import io.github.viveksadhu9725.helpdesk.user.User;

/**
 * A ticket whose life lies in the past, for demo data. Every step says when it happened, and the scheduled
 * jobs that would have run in between are caught up on.
 *
 * <p>It uses the same rules as the services (workflow, SLA, history), so it can't end up in a state that a
 * real ticket could not reach. What it leaves out are checks of user input, notifications and emails. Nothing
 * is saved: see {@link PastTicketWriter}.
 */
public final class PastTicket {

	/**
	 * @param dueTimes of a priority, counted from a moment
	 * @param autoCloseDays after which a resolved ticket closes by itself
	 * @param reopenDays for which the customer can reopen a resolved ticket
	 */
	public record Rules(BiFunction<Priority, Instant, SlaDueTimes> dueTimes, int autoCloseDays, int reopenDays) {
	}

	/** The minute of the hour at which tickets are closed, as in {@code helpdesk.jobs.auto-close-cron}. */
	private static final Duration AUTO_CLOSE_MINUTE = Duration.ofMinutes(10);

	private final Rules rules;

	private final Ticket ticket;

	private final List<TicketComment> comments = new ArrayList<>();

	private final List<TicketChange> changes = new ArrayList<>();

	private Instant now;

	/** The parameters are those of {@link Ticket}. */
	public PastTicket(Rules rules, String title, String description, Priority priority, Category category,
			User customer, User createdBy, Instant createdAt) {
		this.rules = rules;
		this.ticket = new Ticket(title, description, priority, category, customer, createdBy, createdAt,
				rules.dueTimes().apply(priority, createdAt));
		this.now = createdAt;
		written();
	}

	/** @param note a public comment that goes with it, or null */
	public void move(User by, TicketStatus to, String note, Instant at) {
		runJobsUntil(at);
		TicketActor role = TicketActor.of(by, ticket);
		TicketTransition step = TicketStateMachine.require(ticket.getStatus(), to, role);
		require(role != TicketActor.OWNER || !step.effects().contains(TicketTransition.Effect.REOPEN)
				|| !at.isAfter(ticket.getResolvedAt().plus(Duration.ofDays(rules.reopenDays()))),
				"can't be reopened any more");
		ticket.apply(step, by, at);
		ticket.recordResponse(by, at);
		written();
		if (note != null) {
			add(new TicketComment(ticket, by, note, false, at));
		}
	}

	public void comment(User by, String body, boolean internal, Instant at) {
		runJobsUntil(at);
		require(ticket.getStatus() != TicketStatus.CLOSED, "gets no more comments");
		add(new TicketComment(ticket, by, body, internal, at));
		if (!internal) {
			ticket.recordResponse(by, at);
		}
		if (!by.getRole().isStaff() && ticket.getStatus() == TicketStatus.WAITING_ON_CUSTOMER) {
			ticket.apply(TicketStateMachine.require(ticket.getStatus(), TicketStatus.IN_PROGRESS, TicketActor.SYSTEM),
					by, at);
		}
		written();
	}

	public void assign(User by, User to, Instant at) {
		runJobsUntil(at);
		TicketService.checkMayAssign(by, ticket.getAssignee() == null ? null : ticket.getAssignee().getId(), to.getId());
		require(ticket.getStatus() != TicketStatus.CLOSED, "can't be assigned");
		require(ticket.getAssignee() == null || by.getRole() == Role.ADMIN, "is already assigned to someone");
		ticket.assignTo(to, by, at);
		written();
	}

	public void changePriority(User by, Priority to, Instant at) {
		runJobsUntil(at);
		require(by.getRole().isStaff() && ticket.getStatus() != TicketStatus.CLOSED, "keeps its priority");
		setPriority(to, by, at);
		written();
	}

	public void changeCategory(User by, Category to, Instant at) {
		runJobsUntil(at);
		require(by.getRole().isStaff() && ticket.getStatus() != TicketStatus.CLOSED, "keeps its category");
		ticket.changeCategory(to, by, at);
		written();
	}

	/** By the customer. */
	public void escalate(String reason, Instant at) {
		runJobsUntil(at);
		require(ticket.getStatus().isActive() && ticket.getEscalatedAt() == null, "can't be escalated");
		ticket.markEscalated(reason, ticket.getCustomer(), at);
		setPriority(ticket.getPriority().oneLevelUp(), ticket.getCustomer(), at);
		written();
	}

	private void setPriority(Priority to, User by, Instant at) {
		ticket.changePriority(to, rules.dueTimes().apply(to, ticket.getCreatedAt()), by, at);
	}

	/**
	 * Moves the time forward and does what the scheduled jobs would have done until then.
	 *
	 * @throws IllegalStateException if this is before something that has already happened
	 */
	public void runJobsUntil(Instant until) {
		require(!until.isBefore(now), "can't go back to " + until);
		for (Instant run = nextJob(); run != null && !run.isAfter(until); run = nextJob()) {
			now = run;
			if (ticket.getStatus() == TicketStatus.RESOLVED) {
				ticket.apply(TicketStateMachine.require(TicketStatus.RESOLVED, TicketStatus.CLOSED, TicketActor.SYSTEM),
						null, run);
				written();
				add(TicketComment.bySystem(ticket, TicketAutoCloseService.explanation(rules.autoCloseDays()), run));
			}
			else {
				for (SlaDeadline deadline : SlaDeadline.values()) {
					SlaBreachService.check(ticket, deadline, rules.dueTimes(), run);
				}
				written();
			}
		}
		now = until;
	}

	/** When a job will next change this ticket, or null for never. */
	private Instant nextJob() {
		if (ticket.getStatus() == TicketStatus.RESOLVED) {
			// The real job waits for an answer of the team. Leaving such a ticket to it is simpler than
			// looking for that answer here.
			boolean customerReplied = comments.stream()
				.anyMatch(comment -> ticket.getCustomer().equals(comment.getAuthor())
						&& comment.getCreatedAt().isAfter(ticket.getResolvedAt()));
			return customerReplied ? null
					: atNext(ChronoUnit.HOURS, AUTO_CLOSE_MINUTE,
							ticket.getResolvedAt().plus(Duration.ofDays(rules.autoCloseDays())));
		}
		if (!ticket.getStatus().isActive()) {
			return null;
		}
		return Stream
			.of(ticket.isFirstResponseBreached() || ticket.getFirstRespondedAt() != null ? Instant.MAX
					: ticket.getFirstResponseDueAt(),
					ticket.isResolutionBreached() ? Instant.MAX : ticket.getResolutionDueAt())
			.min(Instant::compareTo)
			.filter(due -> due != Instant.MAX)
			.map(due -> later(atNext(ChronoUnit.MINUTES, Duration.ZERO, due), now))
			.orElse(null);
	}

	/** The first moment from {@code from} on that is {@code offset} after the start of a minute or an hour. */
	private static Instant atNext(ChronoUnit unit, Duration offset, Instant from) {
		Instant candidate = from.truncatedTo(unit).plus(offset);
		return candidate.isBefore(from) ? candidate.plus(1, unit) : candidate;
	}

	/** A new priority can put a deadline into the past. */
	private static Instant later(Instant one, Instant other) {
		return one.isAfter(other) ? one : other;
	}

	private void add(TicketComment comment) {
		comments.add(comment);
		changes.addAll(comment.takeChanges());
	}

	/** Where the services would save the ticket. */
	private void written() {
		ticket.touch(now);
		changes.addAll(ticket.takeChanges());
	}

	private void require(boolean allowed, String otherwise) {
		if (!allowed) {
			throw new IllegalStateException("'" + ticket.getTitle() + "', which is " + ticket.getStatus() + " at " + now
					+ ", " + otherwise);
		}
	}

	public Ticket ticket() {
		return ticket;
	}

	List<TicketComment> comments() {
		return List.copyOf(comments);
	}

	/** The history, oldest first. */
	List<TicketChange> changes() {
		return List.copyOf(changes);
	}

}
