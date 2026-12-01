package io.github.viveksadhu9725.helpdesk.sla;

import java.util.List;

import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.github.viveksadhu9725.helpdesk.common.security.CurrentUser;
import io.github.viveksadhu9725.helpdesk.sla.dto.SlaPolicyResponse;
import io.github.viveksadhu9725.helpdesk.sla.dto.UpdateSlaPolicyRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;

/** SLA targets per priority: everyone signed in reads them, admins change them. */
@RestController
@RequestMapping("/api/v1/sla-policies")
@Tag(name = "SLA policies", description = "Response and resolution targets per priority")
@ApiResponse(responseCode = "401", description = "Missing, invalid or expired access token (UNAUTHORIZED)",
		content = @Content(mediaType = SlaPolicyController.PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
public class SlaPolicyController {

	static final String PROBLEM_JSON = MediaType.APPLICATION_PROBLEM_JSON_VALUE;

	private final SlaPolicyService slaPolicyService;

	public SlaPolicyController(SlaPolicyService slaPolicyService) {
		this.slaPolicyService = slaPolicyService;
	}

	@GetMapping
	@Operation(summary = "List SLA policies", description = "All four, from LOW to URGENT.")
	@ApiResponse(responseCode = "200", description = "The policies")
	public List<SlaPolicyResponse> list() {
		return slaPolicyService.list();
	}

	@PutMapping("/{priority}")
	@PreAuthorize("hasRole('ADMIN')")
	@Operation(summary = "Change the SLA policy of one priority (admin)",
			description = "Both values are minutes, 1 to 86400 (60 days), and the first response must be due "
					+ "before the resolution. Tickets that already have due times keep them.")
	@ApiResponse(responseCode = "200", description = "The updated policy")
	@ApiResponse(responseCode = "400", description = "Unknown priority or invalid minutes (VALIDATION_FAILED)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "403", description = "The caller is not, or no longer, an active admin (FORBIDDEN)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	public SlaPolicyResponse update(@PathVariable Priority priority, @Valid @RequestBody UpdateSlaPolicyRequest request,
			@AuthenticationPrincipal Jwt jwt) {
		return slaPolicyService.update(CurrentUser.id(jwt), priority, request);
	}

}
