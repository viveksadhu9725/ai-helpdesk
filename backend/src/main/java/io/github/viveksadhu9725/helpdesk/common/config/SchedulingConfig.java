package io.github.viveksadhu9725.helpdesk.common.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Turns on {@code @Scheduled} methods (the jobs). They run on threads of their own, named
 * {@code job-<n>} in the log ({@code spring.task.scheduling} in {@code application.yml}). Each job
 * reads its schedule from a property, and the test profile sets those to {@code "-"}, Spring's value
 * for "never", so jobs don't run on their own in the middle of a test.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
public class SchedulingConfig {
}
