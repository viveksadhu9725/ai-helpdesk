package io.github.viveksadhu9725.helpdesk.common.correlation;

import java.util.Map;

import org.slf4j.MDC;
import org.springframework.core.task.TaskDecorator;

/**
 * Carries the MDC - and so the correlation id - from the thread that submits a task to the thread
 * that runs it.
 *
 * <p>Without this, work handed to an executor starts with an empty MDC, because the MDC belongs to a
 * thread rather than to a request. A notification written because of a request would then be the one
 * part of that request with nothing tying it back.
 *
 * <p>The copy is taken when the task is submitted, not when it runs: by the time a queued task
 * starts, the request that submitted it is usually long finished and its MDC already cleared.
 */
public class MdcTaskDecorator implements TaskDecorator {

	@Override
	public Runnable decorate(Runnable task) {
		Map<String, String> submitted = MDC.getCopyOfContextMap();
		return () -> {
			// Executor threads are reused, so whatever the last task left behind is put back
			// afterwards rather than simply cleared.
			Map<String, String> before = MDC.getCopyOfContextMap();
			apply(submitted);
			try {
				task.run();
			}
			finally {
				apply(before);
			}
		};
	}

	private static void apply(Map<String, String> context) {
		if (context == null) {
			MDC.clear();
		}
		else {
			MDC.setContextMap(context);
		}
	}

}
