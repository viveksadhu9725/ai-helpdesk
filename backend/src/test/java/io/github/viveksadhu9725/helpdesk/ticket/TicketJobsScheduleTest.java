package io.github.viveksadhu9725.helpdesk.ticket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.util.Map;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.task.TaskSchedulingAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.config.CronTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;

import io.github.viveksadhu9725.helpdesk.common.config.SchedulingConfig;
import io.github.viveksadhu9725.helpdesk.settings.SettingsService;

/** The schedules in the real {@code application.yml}. Without this, a job that never runs would go unnoticed. */
class TicketJobsScheduleTest {

	private final ApplicationContextRunner context = new ApplicationContextRunner()
		.withInitializer(new ConfigDataApplicationContextInitializer())
		.withConfiguration(AutoConfigurations.of(TaskSchedulingAutoConfiguration.class))
		.withUserConfiguration(SchedulingConfig.class, SlaBreachJob.class, TicketAutoCloseJob.class)
		.withBean(SlaBreachService.class, () -> mock(SlaBreachService.class))
		.withBean(TicketAutoCloseService.class, () -> mock(TicketAutoCloseService.class))
		.withBean(SettingsService.class, () -> mock(SettingsService.class));

	@Test
	void breachesAreCheckedEveryMinuteAndTicketsClosedEveryHour() {
		context.run(app -> assertThat(schedules(app)).containsExactlyInAnyOrderEntriesOf(
				Map.of(SlaBreachJob.class.getName() + ".run", "0 * * * * *",
						TicketAutoCloseJob.class.getName() + ".run", "0 10 * * * *")));
	}

	@Test
	void theJobsRunOnThreadsOfTheirOwn() {
		context.run(app -> {
			ThreadPoolTaskScheduler scheduler = app.getBean(ThreadPoolTaskScheduler.class);

			assertThat(scheduler.getThreadNamePrefix()).isEqualTo("job-");
			assertThat(scheduler.getScheduledThreadPoolExecutor().getCorePoolSize()).isEqualTo(3);
		});
	}

	@Test
	void theTestProfileTurnsThemOff() {
		context.withPropertyValues("spring.profiles.active=test").run(app -> assertThat(schedules(app)).isEmpty());
	}

	private static Map<String, String> schedules(ApplicationContext app) {
		return app.getBean(ScheduledTaskHolder.class)
			.getScheduledTasks()
			.stream()
			.map(task -> (CronTask) task.getTask())
			.collect(Collectors.toMap(CronTask::toString, CronTask::getExpression));
	}

}
