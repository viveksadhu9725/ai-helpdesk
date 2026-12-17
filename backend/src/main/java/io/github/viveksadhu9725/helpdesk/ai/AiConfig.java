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

	private static final int THREADS = 2;

	/**
	 * Deep enough that a busy morning queues rather than drops, and shallow enough to be a bounded
	 * amount of memory. Past it, work is refused and the refusal is logged with the ticket it was for.
	 */
	private static final int QUEUE_CAPACITY = 1_000;

	private static final int SHUTDOWN_SECONDS = 30;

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

}
