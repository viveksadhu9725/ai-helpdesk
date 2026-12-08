package io.github.viveksadhu9725.helpdesk.ticket;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.viveksadhu9725.helpdesk.sla.Priority;
import io.github.viveksadhu9725.helpdesk.sla.SlaPolicyService;
import io.github.viveksadhu9725.helpdesk.ticket.TicketBatch.Outcome;

/** Finds tickets that missed a deadline and does what follows from it. Used by {@link SlaBreachJob}. */
@Service
public class SlaBreachService {

	private static final Logger log = LoggerFactory.getLogger(SlaBreachService.class);

	private final TicketRepository tickets;

	private final SlaPolicyService slaPolicies;

	private final Clock clock;

	public SlaBreachService(TicketRepository tickets, SlaPolicyService slaPolicies, Clock clock) {
		this.tickets = tickets;
		this.slaPolicies = slaPolicies;
		this.clock = clock;
	}

	@Transactional(readOnly = true)
	List<Long> findOverdue(long afterId, int limit) {
		return tickets.findOverdueIds(clock.instant(), afterId, Limit.of(limit));
	}

	/**
	 * Marks every deadline this ticket has missed by now, and raises the priority by one level for each.
	 * Looks at the ticket again, because it may have changed since it was found.
	 *
	 * <p>A higher priority has earlier due times, so raising it for the first deadline can make the
	 * second one missed as well. It is then marked right away, not by the next run.
	 *
	 * @return empty if there was nothing to do
	 */
	@Transactional
	List<Outcome> check(long id) {
		Ticket ticket = tickets.findByIdForUpdateSkipLocked(id).orElse(null);
		if (ticket == null) {
			return List.of(Outcome.BUSY);
		}
		Instant now = clock.instant();
		Priority before = ticket.getPriority();
		List<SlaDeadline> missed = new ArrayList<>();
		List<Outcome> outcomes = new ArrayList<>();
		for (SlaDeadline deadline : SlaDeadline.values()) {
			if (!ticket.markIfMissed(deadline, now)) {
				continue;
			}
			missed.add(deadline);
			outcomes.add(Outcome.BREACHED);
			Priority raised = ticket.getPriority().oneLevelUp();
			if (ticket.escalateAfterBreach(raised, slaPolicies.dueTimes(raised, ticket.getCreatedAt()), now)) {
				outcomes.add(Outcome.ESCALATED);
			}
		}
		if (!missed.isEmpty()) {
			// Write now, so the log only tells what worked.
			tickets.saveAndFlush(ticket);
			log.info("Ticket {} missed {}, priority {} to {}", ticket.getNumber(), missed, before,
					ticket.getPriority());
		}
		return outcomes;
	}

}
