package io.github.viveksadhu9725.helpdesk.sla;

import java.time.Instant;

/** When a ticket must get its first answer and when it must be resolved. */
public record SlaDueTimes(Instant firstResponseDueAt, Instant resolutionDueAt) {
}
