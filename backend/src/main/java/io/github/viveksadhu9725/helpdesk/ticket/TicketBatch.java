package io.github.viveksadhu9725.helpdesk.ticket;

import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongFunction;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;
import org.springframework.transaction.CannotCreateTransactionException;

/**
 * How a job goes through many tickets: page by page, one at a time, and on to the next one when a
 * ticket fails. Only one page of ids is kept in memory.
 *
 * <p>Every job has its own instance, which allows one run at a time. Spring never starts a scheduled
 * method again before it has ended, so this only matters when something else calls the job.
 */
final class TicketBatch {

	/** What a job did with a ticket. */
	enum Outcome {

		BREACHED,

		ESCALATED,

		CLOSED,

		/** Somebody else was changing the ticket, so it was left for the next run. */
		BUSY

	}

	/** Finds the next ids after the given one, in ascending order. */
	@FunctionalInterface
	interface Finder {

		List<Long> find(long afterId, int limit);

	}

	/**
	 * @param checked how many tickets the search found
	 * @param outcomes every outcome the job can have, also those that did not happen
	 */
	record Summary(int checked, Map<Outcome, Integer> outcomes, int failed) {

		int count(Outcome outcome) {
			return outcomes.getOrDefault(outcome, 0);
		}

		String text() {
			StringBuilder text = new StringBuilder("checked ").append(checked);
			outcomes.forEach((outcome, count) -> text.append(", ")
				.append(outcome.name().toLowerCase(Locale.ROOT))
				.append(' ')
				.append(count));
			return text.append(", failed ").append(failed).toString();
		}

	}

	private static final Logger log = LoggerFactory.getLogger(TicketBatch.class);

	private final String job;

	private final int pageSize;

	private final List<Outcome> possible;

	private final AtomicBoolean running = new AtomicBoolean();

	/** @param possible what the summary lists */
	TicketBatch(String job, int pageSize, Outcome... possible) {
		if (pageSize < 1) {
			throw new IllegalArgumentException("helpdesk.jobs.page-size must be at least 1.");
		}
		this.job = job;
		this.pageSize = pageSize;
		this.possible = List.of(possible);
	}

	/**
	 * Goes through all tickets the finder returns. The id moves on with every ticket, so one that always
	 * fails is tried once per run and never blocks the ones after it.
	 *
	 * @param action runs in a transaction of its own and returns everything it did
	 * @return empty if another run is still going on
	 * @throws RuntimeException if the search fails or the database can't be reached. The other tickets
	 * would fail as well, each after waiting for a connection, so the run ends here.
	 */
	Optional<Summary> run(Finder finder, LongFunction<List<Outcome>> action) {
		if (!running.compareAndSet(false, true)) {
			log.warn("{}: the previous run is still going on, so this one is skipped", job);
			return Optional.empty();
		}
		try {
			long start = System.nanoTime();
			Summary summary = runAll(finder, action);
			long millis = (System.nanoTime() - start) / 1_000_000;
			// Most runs find nothing. At INFO they would fill the log with a line every minute.
			log.atLevel(summary.checked() == 0 ? Level.DEBUG : Level.INFO)
				.log("{}: {}, {} ms", job, summary.text(), millis);
			return Optional.of(summary);
		}
		finally {
			running.set(false);
		}
	}

	private Summary runAll(Finder finder, LongFunction<List<Outcome>> action) {
		Map<Outcome, Integer> outcomes = new EnumMap<>(Outcome.class);
		possible.forEach(outcome -> outcomes.put(outcome, 0));
		int checked = 0;
		int failed = 0;
		long lastId = 0;
		List<Long> page;
		try {
			do {
				page = finder.find(lastId, pageSize);
				for (long id : page) {
					lastId = id;
					checked++;
					try {
						List<Outcome> done = action.apply(id);
						done.forEach(outcome -> outcomes.merge(outcome, 1, Integer::sum));
						if (done.contains(Outcome.BUSY)) {
							log.info("{}: somebody is changing the ticket with id {}, the next run tries it again",
									job, id);
						}
					}
					catch (CannotCreateTransactionException ex) {
						throw ex;
					}
					catch (RuntimeException ex) {
						failed++;
						log.error("{}: the ticket with id {} failed, the next run tries it again", job, id, ex);
					}
				}
			}
			while (page.size() == pageSize);
		}
		catch (RuntimeException ex) {
			// Without the stack trace: Spring logs the exception of a scheduled method.
			log.error("{}: stopped early. So far: {}", job, new Summary(checked, outcomes, failed).text());
			throw ex;
		}
		return new Summary(checked, outcomes, failed);
	}

}
