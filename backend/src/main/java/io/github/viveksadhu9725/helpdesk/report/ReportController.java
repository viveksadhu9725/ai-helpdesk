package io.github.viveksadhu9725.helpdesk.report;

import java.time.Instant;

import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import io.github.viveksadhu9725.helpdesk.common.security.CurrentUser;
import io.github.viveksadhu9725.helpdesk.common.web.SingleParameters;
import io.github.viveksadhu9725.helpdesk.report.dto.ReportSummaryResponse;
import io.github.viveksadhu9725.helpdesk.report.dto.ReportTrendResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;

/** Reports. {@code SecurityConfig} keeps customers out; the service checks the current role again. */
@RestController
@RequestMapping("/api/v1/reports")
@Tag(name = "Reports", description = "How the helpdesk is doing. Agents and admins only")
@ApiResponse(responseCode = "400", description = "Invalid period or interval (VALIDATION_FAILED)",
		content = @Content(mediaType = ReportController.PROBLEM_JSON,
				schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "401",
		description = "Missing, invalid or expired access token, or the account was disabled (UNAUTHORIZED)",
		content = @Content(mediaType = ReportController.PROBLEM_JSON,
				schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "403", description = "The caller is a customer (FORBIDDEN)",
		content = @Content(mediaType = ReportController.PROBLEM_JSON,
				schema = @Schema(implementation = ProblemDetail.class)))
public class ReportController {

	static final String PROBLEM_JSON = MediaType.APPLICATION_PROBLEM_JSON_VALUE;

	private static final String FROM = "Start of the period, included. Without it the period has "
			+ ReportPeriod.DEFAULT_DAYS + " days (UTC), the last one included";

	private static final String TO = "End of the period, not included. Now if left out. At most "
			+ ReportPeriod.MAX_DAYS + " days after the start";

	private final ReportService reportService;

	public ReportController(ReportService reportService) {
		this.reportService = reportService;
	}

	@GetMapping("/summary")
	@Operation(summary = "The numbers of one period", description = "Volumes, response and resolution times, missed "
			+ "deadlines, escalations and the work of every agent. Durations are in minutes.")
	@ApiResponse(responseCode = "200", description = "The summary")
	public ReportSummaryResponse summary(
			@Parameter(description = FROM, example = "2026-12-01T00:00:00Z") @RequestParam(required = false) Instant from,
			@Parameter(description = TO, example = "2027-01-01T00:00:00Z") @RequestParam(required = false) Instant to,
			@AuthenticationPrincipal Jwt jwt, HttpServletRequest request) {
		SingleParameters.check(request, "from", "to");
		return reportService.summary(CurrentUser.id(jwt), from, to);
	}

	@GetMapping("/trend")
	@Operation(summary = "Created and resolved tickets over time", description = "One bucket for every day or week "
			+ "(UTC, weeks start on Monday), also for those without tickets.")
	@ApiResponse(responseCode = "200", description = "The trend")
	public ReportTrendResponse trend(
			@Parameter(description = FROM, example = "2026-12-01T00:00:00Z") @RequestParam(required = false) Instant from,
			@Parameter(description = TO, example = "2027-01-01T00:00:00Z") @RequestParam(required = false) Instant to,
			@Parameter(description = "Length of a bucket",
					schema = @Schema(allowableValues = { "day", "week" }, defaultValue = "day"))
			@RequestParam(defaultValue = "day") String interval,
			@AuthenticationPrincipal Jwt jwt, HttpServletRequest request) {
		SingleParameters.check(request, "from", "to", "interval");
		return reportService.trend(CurrentUser.id(jwt), from, to, interval);
	}

}
