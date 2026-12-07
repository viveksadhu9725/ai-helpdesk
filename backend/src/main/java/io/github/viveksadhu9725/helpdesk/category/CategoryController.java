package io.github.viveksadhu9725.helpdesk.category;

import java.net.URI;
import java.util.List;

import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import io.github.viveksadhu9725.helpdesk.category.dto.CategoryResponse;
import io.github.viveksadhu9725.helpdesk.category.dto.CreateCategoryRequest;
import io.github.viveksadhu9725.helpdesk.category.dto.UpdateCategoryRequest;
import io.github.viveksadhu9725.helpdesk.common.security.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;

/**
 * Ticket categories: everyone signed in reads them, admins change them. Writes are refused for
 * other roles twice: by a URL rule in {@code SecurityConfig} before the body is read, and by
 * {@code @PreAuthorize} here.
 */
@RestController
@RequestMapping("/api/v1/categories")
@Tag(name = "Categories", description = "What a ticket is about. Everyone signed in reads; admins change.")
@ApiResponse(responseCode = "401", description = "Missing, invalid or expired access token (UNAUTHORIZED)",
		content = @Content(mediaType = CategoryController.PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
public class CategoryController {

	static final String PROBLEM_JSON = MediaType.APPLICATION_PROBLEM_JSON_VALUE;

	private final CategoryService categoryService;

	public CategoryController(CategoryService categoryService) {
		this.categoryService = categoryService;
	}

	@GetMapping
	@PreAuthorize("!#all or hasRole('ADMIN')")
	@Operation(summary = "List categories", description = "Active categories sorted by name, ignoring case. "
			+ "Admins can add `all=true` to include inactive ones; other roles get a 403 for that.")
	@ApiResponse(responseCode = "200", description = "The categories")
	@ApiResponse(responseCode = "403", description = "`all=true` from someone who is not an admin (FORBIDDEN)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	public List<CategoryResponse> list(
			@Parameter(description = "Admins only: include inactive categories") @RequestParam(defaultValue = "false") boolean all) {
		return categoryService.list(all);
	}

	@GetMapping("/{id}")
	@Operation(summary = "Get one category", description = "Also returns inactive categories.")
	@ApiResponse(responseCode = "200", description = "The category")
	@ApiResponse(responseCode = "404", description = "No such category (NOT_FOUND)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	public CategoryResponse get(@PathVariable long id) {
		return categoryService.get(id);
	}

	@PostMapping
	@PreAuthorize("hasRole('ADMIN')")
	@Operation(summary = "Create a category (admin)")
	@ApiResponse(responseCode = "201", description = "Created; Location points to the new category")
	@ApiResponse(responseCode = "400", description = "Invalid fields (VALIDATION_FAILED)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "403", description = "The caller is not, or no longer, an active admin (FORBIDDEN)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "409", description = "A category with this name exists, ignoring case (CONFLICT)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	public ResponseEntity<CategoryResponse> create(@Valid @RequestBody CreateCategoryRequest request,
			@AuthenticationPrincipal Jwt jwt) {
		CategoryResponse created = categoryService.create(CurrentUser.id(jwt), request);
		return ResponseEntity.created(URI.create("/api/v1/categories/" + created.id())).body(created);
	}

	@PatchMapping("/{id}")
	@PreAuthorize("hasRole('ADMIN')")
	@Operation(summary = "Rename, describe, deactivate or reactivate a category (admin)",
			description = "Only the fields in the body change.")
	@ApiResponse(responseCode = "200", description = "The updated category")
	@ApiResponse(responseCode = "400", description = "Invalid fields (VALIDATION_FAILED)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "403", description = "The caller is not, or no longer, an active admin (FORBIDDEN)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "404", description = "No such category (NOT_FOUND)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "409", description = "Another category has this name, ignoring case (CONFLICT)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	public CategoryResponse update(@PathVariable long id, @Valid @RequestBody UpdateCategoryRequest request,
			@AuthenticationPrincipal Jwt jwt) {
		return categoryService.update(CurrentUser.id(jwt), id, request);
	}

	@DeleteMapping("/{id}")
	@PreAuthorize("hasRole('ADMIN')")
	@Operation(summary = "Delete a category (admin)",
			description = "A category that tickets still refer to is deactivated instead, so those tickets keep it.")
	@ApiResponse(responseCode = "204", description = "Deleted, or deactivated because it is in use")
	@ApiResponse(responseCode = "403", description = "The caller is not, or no longer, an active admin (FORBIDDEN)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	@ApiResponse(responseCode = "404", description = "No such category (NOT_FOUND)",
			content = @Content(mediaType = PROBLEM_JSON, schema = @Schema(implementation = ProblemDetail.class)))
	public ResponseEntity<Void> delete(@PathVariable long id, @AuthenticationPrincipal Jwt jwt) {
		categoryService.delete(CurrentUser.id(jwt), id);
		return ResponseEntity.noContent().build();
	}

}
