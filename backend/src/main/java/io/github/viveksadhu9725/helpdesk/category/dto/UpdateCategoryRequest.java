package io.github.viveksadhu9725.helpdesk.category.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Size;

/** A partial update: a missing (or null) field is left unchanged. */
public record UpdateCategoryRequest(
		@Schema(example = "Hostel and mess", nullable = true)
		@Size(min = 1, max = 60, message = "Name must be 1 to 60 characters long.")
		String name,

		@Schema(example = "Rooms, mess food and hostel fees.", nullable = true, description = "An empty text clears it")
		@Size(max = 500, message = "Description must be at most 500 characters long.")
		String description,

		@Schema(example = "false", nullable = true, description = "false hides the category from new tickets")
		Boolean active) {

	/** A name of only spaces becomes empty and is rejected by the size rule. */
	public UpdateCategoryRequest {
		name = name == null ? null : name.strip();
		description = description == null ? null : description.strip();
	}

}
