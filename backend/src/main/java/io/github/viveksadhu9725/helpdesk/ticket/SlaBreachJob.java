package io.github.viveksadhu9725.helpdesk.ticket;

import java.util.Optional;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import io.github.viveksadhu9725.helpdesk.ticket.TicketBatch.Outcome;

/**
 * Marks missed deadlines, every minute by default ({@code helpdesk.jobs.sla-breach-cron}). Running it
 * again is safe: a marked deadline is not found a second time.
 */
@Component
public class SlaBreachJob {

	private final SlaBreachService breaches;

	private final TicketBatch batch;

	public SlaBreachJob(SlaBreachService breaches, @Value("${helpdesk.jobs.page-size}") int pageSize) {
		this.breaches = breaches;
		this.batch = new TicketBatch("SLA breach job", pageSize, Outcome.BREACHED, Outcome.ESCALATED, Outcome.BUSY);
	}

	/** @return what happened, for tests; empty if another run is still going on */
	@Scheduled(cron = "${helpdesk.jobs.sla-breach-cron}", zone = "UTC")
	Optional<TicketBatch.Summary> run() {
		return batch.run(breaches::findOverdue, breaches::check);
	}

}
