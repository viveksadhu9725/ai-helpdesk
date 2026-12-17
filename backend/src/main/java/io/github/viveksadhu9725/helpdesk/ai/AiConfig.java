package io.github.viveksadhu9725.helpdesk.ai;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.DependsOn;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import io.github.viveksadhu9725.helpdesk.common.correlation.MdcTaskDecorator;

/**
 * The threads that talk to the AI service, apart from those of requests, jobs and notifications.
 *
 * <p>A pool of its own because of how long these calls are: the backend waits up to 25 seconds for one
 * (see {@link AiClient#READ_TIMEOUT}). Run on the request thread, a slow AI service would make creating
 * a ticket slow, and a broken one would make it fail - an optional dependency deciding whether the
 * product works. Run on the notification pool, one stalled classification would hold up every email for
 * half a minute.
 *
 * <p>Two threads, not one: each holds its thread for as long as the call lasts, so a single thread would
 * work through a burst of new tickets at two or three a minute. Not many more either, because every call
 * spends a share of a provider's quota that the whole institute shares, and the AI service is one
 * process in front of one model.
 *
 * <p>{@code @EnableAsync} is not repeated here; {@code NotificationConfig} switches it on once for the
 * whole application.
 */
@Configuration(proxyBeanMethods = false)
public class AiConfig {

	static final String AI_EXECUTOR = "aiExecutor";

	static final String KB_EXECUTOR = "kbExecutor";

	private static final int THREADS = 2;

	/**
	 * Deep enough that a busy morning queues rather than drops, and shallow enough to be a bounded
	 * amount of memory. Past it, work is refused and the refusal is logged with the ticket it was for.
	 */
	private static final int QUEUE_CAPACITY = 1_000;

	/**
	 * Knowledge-base documents are uploaded a handful at a time by an admin, not a thousand at a time
	 * by customers, so the queue that holds them is far shorter than the one for tickets.
	 */
	private static final int KB_QUEUE_CAPACITY = 50;

	private static final int SHUTDOWN_SECONDS = 30;

	/**
	 * Far shorter than {@link #SHUTDOWN_SECONDS}: an ingest in flight can legitimately be in the
	 * middle of a call lasting nearly two minutes, which is longer than the whole of
	 * {@code spring.lifecycle.timeout-per-shutdown-phase}. Waiting for it would hold up every stop
	 * for nothing - a document caught by a restart stays {@code PENDING}, and reindexing it costs a
	 * click.
	 */
	private static final int KB_SHUTDOWN_SECONDS = 5;

	/**
	 * Must stop before the database does, hence {@code @DependsOn}: the last thing each of these tasks
	 * does is write a suggestion to a ticket.
	 *
	 * <p>{@code defaultCandidate = false}, like the notification executors, so that Spring Boot still
	 * creates its own application executor for everything else.
	 */
	@Bean(name = AI_EXECUTOR, defaultCandidate = false)
	@DependsOn("entityManagerFactory")
	ThreadPoolTaskExecutor aiExecutor() {
		ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
		executor.setThreadNamePrefix("ai-");
		// So that the AI service's log lines for this work carry the correlation id of the request
		// that caused it, and one word finds the whole story across both services.
		executor.setTaskDecorator(new MdcTaskDecorator());
		executor.setCorePoolSize(THREADS);
		executor.setMaxPoolSize(THREADS);
		executor.setQueueCapacity(QUEUE_CAPACITY);
		// A suggestion in flight when the server is asked to stop is worth the few seconds it needs:
		// the alternative is a ticket left PENDING for ever.
		executor.setAcceptTasksAfterContextClose(true);
		executor.setWaitForTasksToCompleteOnShutdown(true);
		executor.setAwaitTerminationSeconds(SHUTDOWN_SECONDS);
		return executor;
	}

	/**
	 * The threads that index knowledge-base documents, separate from the pool above.
	 *
	 * <p>Separate because of the length of the work. One ingest is as much as
	 * {@link AiClient#KB_INGEST_READ_TIMEOUT} - nearly two minutes - against 25 seconds for a
	 * classification, and the two share nothing but a provider. On one pool, an admin uploading a
	 * handbook would stop new tickets being classified for as long as it took, which is the kind of
	 * coupling that only shows up on the morning somebody uploads eight documents at once.
	 *
	 * <p>Two threads, like the classification pool, and for the opposite reason: not because the work
	 * is frequent - an upload is a rare, deliberate act - but so that one slow document does not hold
	 * up the seven behind it when the demo data is seeded or a whole knowledge base is reindexed after
	 * a change of embedding model.
	 *
	 * <p>A short queue, because the work that goes on it is short-lived and admin-initiated. Past it,
	 * work is refused and the refusal is logged with the document it was for; the document stays
	 * {@code PENDING} and can be reindexed, which is the remedy for everything on this path.
	 */
	@Bean(name = KB_EXECUTOR, defaultCandidate = false)
	@DependsOn("entityManagerFactory")
	ThreadPoolTaskExecutor kbExecutor() {
		ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
		executor.setThreadNamePrefix("kb-");
		executor.setTaskDecorator(new MdcTaskDecorator());
		executor.setCorePoolSize(THREADS);
		executor.setMaxPoolSize(THREADS);
		executor.setQueueCapacity(KB_QUEUE_CAPACITY);
		executor.setAcceptTasksAfterContextClose(true);
		executor.setWaitForTasksToCompleteOnShutdown(true);
		executor.setAwaitTerminationSeconds(KB_SHUTDOWN_SECONDS);
		return executor;
	}

}
