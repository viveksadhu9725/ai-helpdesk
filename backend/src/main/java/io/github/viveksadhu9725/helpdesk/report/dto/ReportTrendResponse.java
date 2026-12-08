package io.github.viveksadhu9725.helpdesk.report.dto;

import java.time.Instant;
import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;

/** What came in and what was finished, day by day or week by week. */
public record ReportTrendResponse(
		@Schema(description = "Start of the period, included")
		Instant from,

		@Schema(description = "End of the period, not included")
		Instant to,

		@Schema(example = "day")
		String interval,

		@Schema(description = "Without gaps, oldest first")
		List<TrendBucket> buckets) {

	public record TrendBucket(
			@Schema(description = "Start of the day or week in UTC; for the first bucket, the start of the period")
			Instant from,

			@Schema(description = "End of the day or week, not included; for the last bucket, the end of the period")
			Instant to,

			@Schema(example = "3")
			long created,

			@Schema(example = "2")
			long resolved,

			@Schema(description = "Closed without a solution", example = "0")
			long cancelled,

			@Schema(description = "Not resolved and not cancelled at the end of the bucket", example = "12")
			long backlog) {
	}

}
