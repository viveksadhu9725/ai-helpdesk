package io.github.viveksadhu9725.helpdesk.sla.dto;

import io.github.viveksadhu9725.helpdesk.sla.SlaPolicy;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

/** New SLA targets for one priority. The first response must be due before the resolution. */
public record UpdateSlaPolicyRequest(
		@Schema(example = "60", minimum = "1", maximum = "" + SlaPolicy.MAX_MINUTES)
		@NotNull(message = "First response minutes are required.")
		@Positive(message = "First response minutes must be greater than 0.")
		@Max(value = SlaPolicy.MAX_MINUTES, message = "First response minutes must be at most 86400 (60 days).")
		Integer firstResponseMinutes,

		@Schema(example = "720", minimum = "2", maximum = "" + SlaPolicy.MAX_MINUTES)
		@NotNull(message = "Resolution minutes are required.")
		@Positive(message = "Resolution minutes must be greater than 0.")
		@Max(value = SlaPolicy.MAX_MINUTES, message = "Resolution minutes must be at most 86400 (60 days).")
		Integer resolutionMinutes) {
}
