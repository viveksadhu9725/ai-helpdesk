package io.github.viveksadhu9725.helpdesk.ticket;

import java.util.Optional;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import io.github.viveksadhu9725.helpdesk.settings.SettingKey;
import io.github.viveksadhu9725.helpdesk.settings.SettingsService;
import io.github.viveksadhu9725.helpdesk.ticket.TicketBatch.Outcome;

/**
 * Closes tickets that have been resolved for {@code ticket.auto_close_days}, once an hour by default
 * ({@code helpdesk.jobs.auto-close-cron}). Running it again is safe: a closed ticket is not found a
 * second time.
 */
@Component
public class TicketAutoCloseJob {

	private final TicketAutoCloseService autoClose;

	private final SettingsService settings;

	private final TicketBatch batch;

	public TicketAutoCloseJob(TicketAutoCloseService autoClose, SettingsService settings,
			@Value("${helpdesk.jobs.page-size}") int pageSize) {
		this.autoClose = autoClose;
		this.settings = settings;
		this.batch = new TicketBatch("Auto-close job", pageSize, Outcome.CLOSED, Outcome.BUSY);
	}

	/** @return what happened, for tests; empty if another run is still going on */
	@Scheduled(cron = "${helpdesk.jobs.auto-close-cron}", zone = "UTC")
	Optional<TicketBatch.Summary> run() {
		int days = settings.getInt(SettingKey.AUTO_CLOSE_DAYS);
		return batch.run((afterId, limit) -> autoClose.findForgotten(days, afterId, limit),
				id -> autoClose.close(id, days));
	}

}
