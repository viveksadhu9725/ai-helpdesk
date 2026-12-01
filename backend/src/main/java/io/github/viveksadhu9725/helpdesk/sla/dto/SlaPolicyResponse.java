package io.github.viveksadhu9725.helpdesk.sla.dto;

import java.time.Instant;

import io.github.viveksadhu9725.helpdesk.sla.Priority;
import io.swagger.v3.oas.annotations.media.Schema;

/** The SLA targets for one priority. */
public record SlaPolicyResponse(
		@Schema(example = "HIGH")
		Priority priority,

		@Schema(example = "120", description = "Minutes until the first public answer is due")
		int firstResponseMinutes,

		@Schema(example = "1440", description = "Minutes until the ticket must be resolved")
		int resolutionMinutes,

		Instant updatedAt) {
}
