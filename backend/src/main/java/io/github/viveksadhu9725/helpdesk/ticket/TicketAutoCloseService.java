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
 * <p>A ticket whose customer wrote something after it was resolved stays as it is. It may say "still
 * broken", so somebody has to read it.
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
		return tickets.findForgottenIds(resolvedUntil(days, clock.instant()), afterId, Limit.of(limit));
	}

	/**
	 * Closes this ticket and tells the customer why, all or nothing. Looks at the ticket again, because
	 * it may have changed since it was found. The lock keeps new comments out until it is closed.
	 *
	 * @param days how long it must have been resolved
	 * @return empty if it should no longer be closed
	 */
	@Transactional
	List<Outcome> close(long id, int days) {
		Ticket ticket = tickets.findByIdForUpdateSkipLocked(id).orElse(null);
		if (ticket == null) {
			return List.of(Outcome.BUSY);
		}
		Instant now = clock.instant();
		if (ticket.getStatus() != TicketStatus.RESOLVED || ticket.getResolvedAt().isAfter(resolvedUntil(days, now))
				|| comments.customerRepliedAfter(id, ticket.getResolvedAt())) {
			return List.of();
		}
		ticket.apply(TicketStateMachine.require(ticket.getStatus(), TicketStatus.CLOSED, TicketActor.SYSTEM), null, now);
		tickets.saveAndFlush(ticket);
		comments.save(TicketComment.bySystem(ticket, explanation(days), now));
		log.info("Closed ticket {}, which was resolved at {}", ticket.getNumber(), ticket.getResolvedAt());
		return List.of(Outcome.CLOSED);
	}

	private static Instant resolvedUntil(int days, Instant now) {
		return now.minus(Duration.ofDays(days));
	}

	private static String explanation(int days) {
		return "This ticket was closed automatically, because there was no reply for " + days
				+ (days == 1 ? " day" : " days")
				+ " after it was resolved. If you still need help, please create a new ticket.";
	}

}
