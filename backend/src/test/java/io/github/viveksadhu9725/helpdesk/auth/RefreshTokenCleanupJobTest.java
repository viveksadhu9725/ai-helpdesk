package io.github.viveksadhu9725.helpdesk.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.scheduling.config.CronTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;

import io.github.viveksadhu9725.helpdesk.common.config.SchedulingConfig;

class RefreshTokenCleanupJobTest {

	private final RefreshTokenService refreshTokens = mock(RefreshTokenService.class);

	private final ApplicationContextRunner context = new ApplicationContextRunner()
		.withUserConfiguration(SchedulingConfig.class, RefreshTokenCleanupJob.class)
		.withBean(RefreshTokenService.class, () -> refreshTokens);

	@Test
	void runDeletesExpiredTokens() {
		new RefreshTokenCleanupJob(refreshTokens).deleteExpiredTokens();

		verify(refreshTokens).deleteExpired();
	}

	@Test
	void jobIsScheduledWithTheConfiguredCronExpressionInUtc() {
		context.withPropertyValues("helpdesk.refresh-token.cleanup-cron=0 30 3 * * *").run(app -> {
			var tasks = app.getBean(ScheduledTaskHolder.class).getScheduledTasks();

			assertThat(tasks).hasSize(1);
			var task = (CronTask) tasks.iterator().next().getTask();
			assertThat(task.getExpression()).isEqualTo("0 30 3 * * *");
			assertThat(task.toString()).contains("deleteExpiredTokens");
		});
	}

	@Test
	void dashTurnsTheJobOff() {
		context.withPropertyValues("helpdesk.refresh-token.cleanup-cron=-").run(app -> {
			assertThat(app).hasNotFailed();
			assertThat(app.getBean(ScheduledTaskHolder.class).getScheduledTasks()).isEmpty();
		});
	}

}
