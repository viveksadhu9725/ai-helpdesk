package io.github.viveksadhu9725.helpdesk.common.correlation;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

/** What the decorator has to do for background work to keep the id of the request that started it. */
class MdcTaskDecoratorTest {

	private final MdcTaskDecorator decorator = new MdcTaskDecorator();

	@AfterEach
	void clearMdc() {
		MDC.clear();
	}

	@Test
	void aTaskRunsWithTheMdcOfTheThreadThatSubmittedIt() throws Exception {
		MDC.put(CorrelationId.MDC_KEY, "from-the-request");
		String[] seen = new String[1];
		Runnable task = decorator.decorate(() -> seen[0] = CorrelationId.current());

		runOnAnotherThread(task);

		assertThat(seen[0]).isEqualTo("from-the-request");
	}

	/**
	 * The copy is taken at submission and not at execution, which is the whole point: by the time a
	 * queued notification runs, the request that asked for it has finished and cleared its own MDC.
	 */
	@Test
	void theIdIsTakenWhenTheTaskIsSubmittedNotWhenItRuns() throws Exception {
		MDC.put(CorrelationId.MDC_KEY, "at-submission");
		String[] seen = new String[1];
		Runnable task = decorator.decorate(() -> seen[0] = CorrelationId.current());
		MDC.clear();

		runOnAnotherThread(task);

		assertThat(seen[0]).isEqualTo("at-submission");
	}

	/** Executor threads are reused, so one task must not leave its id behind for the next one. */
	@Test
	void aTaskLeavesTheThreadAsItFoundIt() throws Exception {
		MDC.put(CorrelationId.MDC_KEY, "first");
		Runnable task = decorator.decorate(() -> {
		});
		String[] afterwards = new String[1];

		ExecutorService thread = Executors.newSingleThreadExecutor();
		try {
			thread.submit(task).get(5, TimeUnit.SECONDS);
			thread.submit(() -> afterwards[0] = CorrelationId.current()).get(5, TimeUnit.SECONDS);
		}
		finally {
			thread.shutdown();
		}

		assertThat(afterwards[0]).isNull();
	}

	private static void runOnAnotherThread(Runnable task) throws Exception {
		ExecutorService thread = Executors.newSingleThreadExecutor();
		try {
			thread.submit(task).get(5, TimeUnit.SECONDS);
		}
		finally {
			thread.shutdown();
		}
	}

}
