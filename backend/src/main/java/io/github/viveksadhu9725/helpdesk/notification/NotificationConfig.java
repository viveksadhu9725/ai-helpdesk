package io.github.viveksadhu9725.helpdesk.notification;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.DependsOn;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import io.github.viveksadhu9725.helpdesk.common.correlation.MdcTaskDecorator;

/**
 * The threads that notify people, apart from those of requests and jobs. Notifications and emails have
 * one thread each, so a slow mail server never holds up what people see in the app.
 *
 * <p>The queues are in memory and limited. When one is full, new work is refused and logged. At shutdown
 * the threads get some seconds to finish what is waiting.
 *
 * <p>{@code defaultCandidate = false}: otherwise Spring Boot would not create its own executor.
 */
@Configuration(proxyBeanMethods = false)
@EnableAsync
public class NotificationConfig {

	static final String NOTIFICATION_EXECUTOR = "notificationExecutor";

	static final String MAIL_EXECUTOR = "mailExecutor";

	private static final int QUEUE_CAPACITY = 10_000;

	private static final int SHUTDOWN_SECONDS = 10;

	/** Must stop before the database and the emails do, hence {@code @DependsOn}. */
	@Bean(name = NOTIFICATION_EXECUTOR, defaultCandidate = false)
	@DependsOn({ "entityManagerFactory", MAIL_EXECUTOR })
	ThreadPoolTaskExecutor notificationExecutor() {
		return singleThread("notify-");
	}

	@Bean(name = MAIL_EXECUTOR, defaultCandidate = false)
	ThreadPoolTaskExecutor mailExecutor() {
		return singleThread("mail-");
	}

	private static ThreadPoolTaskExecutor singleThread(String namePrefix) {
		ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
		executor.setThreadNamePrefix(namePrefix);
		// Work started because of a request keeps that request's correlation id.
		executor.setTaskDecorator(new MdcTaskDecorator());
		executor.setCorePoolSize(1);
		executor.setMaxPoolSize(1);
		executor.setQueueCapacity(QUEUE_CAPACITY);
		// The last requests of a stopping server still have something to tell.
		executor.setAcceptTasksAfterContextClose(true);
		executor.setWaitForTasksToCompleteOnShutdown(true);
		executor.setAwaitTerminationSeconds(SHUTDOWN_SECONDS);
		return executor;
	}

}
