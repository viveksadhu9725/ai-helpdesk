package io.github.viveksadhu9725.helpdesk.ticket;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.viveksadhu9725.helpdesk.ticket.TicketBatch.Outcome;

/**
 * Closes resolved tickets the customer no longer reacts to. Used by {@link TicketAutoCloseJob}.
 *
 * <p>When the customer wrote something after it was resolved, the ticket stays as it is until the team
 * has answered. It may say "still broken". After the answer the customer gets the same days again.
 */
@Service
public class TicketAutoCloseService {

	private static final Logger log = LoggerFactory.getLogger(TicketAutoCloseService.class);

	private final TicketRepository tickets;

	private final TicketCommentRepository comments;

	private final Clock clock;

	public TicketAutoCloseService(TicketRepository tickets, TicketCommentRepository comments, Clock clock) {
		this.tickets = tickets;
		this.comments = comments;
		this.clock = clock;
	}

	@Transactional(readOnly = true)
	List<Long> findForgotten(int days, long afterId, int limit) {
		return tickets.findForgottenIds(daysBefore(days, clock.instant()), afterId, Limit.of(limit));
	}

	/**
	 * Closes this ticket and tells the customer why, all or nothing. Looks at the ticket again, because
	 * it may have changed since it was found. The lock keeps new comments out until it is closed.
	 *
	 * @param days how long the solution and the last answer must have been there
	 * @return empty if it should no longer be closed
	 */
	@Transactional
	List<Outcome> close(long id, int days) {
		Ticket ticket = tickets.findByIdForUpdateSkipLocked(id).orElse(null);
		if (ticket == null) {
			return List.of(Outcome.BUSY);
		}
		Instant now = clock.instant();
		Instant until = daysBefore(days, now);
		if (ticket.getStatus() != TicketStatus.RESOLVED || ticket.getResolvedAt().isAfter(until)
				|| comments.hasOpenReply(id, until)) {
			return List.of();
		}
		ticket.apply(TicketStateMachine.require(ticket.getStatus(), TicketStatus.CLOSED, TicketActor.SYSTEM), null, now);
		tickets.saveAndFlush(ticket);
		comments.save(TicketComment.bySystem(ticket, explanation(days), now));
		log.info("Closed ticket {}, which was resolved at {}", ticket.getNumber(), ticket.getResolvedAt());
		return List.of(Outcome.CLOSED);
	}

	private static Instant daysBefore(int days, Instant now) {
		return now.minus(Duration.ofDays(days));
	}

	private static String explanation(int days) {
		return "This ticket was closed automatically, because we have not heard from you for " + days
				+ (days == 1 ? " day" : " days") + ". If you still need help, please create a new ticket.";
	}

}
