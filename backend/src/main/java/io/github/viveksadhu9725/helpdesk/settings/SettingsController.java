package io.github.viveksadhu9725.helpdesk.settings;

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
import io.github.viveksadhu9725.helpdesk.settings.dto.SettingResponse;
import io.github.viveksadhu9725.helpdesk.settings.dto.UpdateSettingRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;

/**
 * App-wide settings, for admins only (a URL rule in {@code SecurityConfig} and
 * {@code @PreAuthorize} here). Only the keys in {@link SettingKey} exist.
 */
@RestController
@RequestMapping("/api/v1/settings")
@PreAuthorize("hasRole('ADMIN')")
@Tag(name = "Settings", description = "Admin only: settings that change behaviour without a deploy")
@ApiResponse(responseCode = "401", description = "Missing, invalid or expired access token (UNAUTHORIZED)",
		content = @Content(mediaType = SettingsController.PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
@ApiResponse(responseCode = "403", description = "The caller is not, or no longer, an active admin (FORBIDDEN)",
		content = @Content(mediaType = SettingsController.PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
public class SettingsController {

	static final String PROBLEM_JSON = MediaType.APPLICATION_PROBLEM_JSON_VALUE;

	private final SettingsService settingsService;

	public SettingsController(SettingsService settingsService) {
		this.settingsService = settingsService;
	}

	@GetMapping
	@Operation(summary = "List settings", description = "Every setting with its value in effect, default, type, "
			+ "range and whether an admin has changed it.")
	@ApiResponse(responseCode = "200", description = "The settings")
	public List<SettingResponse> list(@AuthenticationPrincipal Jwt jwt) {
		return settingsService.list(CurrentUser.id(jwt));
	}

	@GetMapping("/{key}")
	@Operation(summary = "Get one setting")
	@ApiResponse(responseCode = "200", description = "The setting")
	@ApiResponse(responseCode = "404", description = "No setting with this key (NOT_FOUND)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	public SettingResponse get(@Parameter(example = "ticket.auto_close_days") @PathVariable String key,
			@AuthenticationPrincipal Jwt jwt) {
		return settingsService.get(CurrentUser.id(jwt), key);
	}

	@PutMapping("/{key}")
	@Operation(summary = "Change one setting",
			description = "The value must match the setting's type and range: `true`/`false` for BOOLEAN, a whole "
					+ "number between `min` and `max` for INTEGER.")
	@ApiResponse(responseCode = "200", description = "The setting with its new value")
	@ApiResponse(responseCode = "400", description = "Invalid value (VALIDATION_FAILED, field `value`)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "404", description = "No setting with this key (NOT_FOUND)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	public SettingResponse update(@Parameter(example = "ticket.auto_close_days") @PathVariable String key,
			@Valid @RequestBody UpdateSettingRequest request, @AuthenticationPrincipal Jwt jwt) {
		return settingsService.update(CurrentUser.id(jwt), key, request);
	}

}
