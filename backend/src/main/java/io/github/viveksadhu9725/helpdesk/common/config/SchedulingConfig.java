package io.github.viveksadhu9725.helpdesk.common.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Turns on {@code @Scheduled} methods (housekeeping jobs). Each job reads its schedule from a
 * property, and the test profile sets those to {@code "-"}, Spring's value for "never", so jobs
 * don't run on their own in the middle of a test.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
public class SchedulingConfig {
}
