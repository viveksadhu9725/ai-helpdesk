package io.github.viveksadhu9725.helpdesk.category.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** A new category. Surrounding spaces are removed before validation. */
public record CreateCategoryRequest(
		@Schema(example = "Hostel")
		@NotBlank(message = "Name is required.")
		@Size(max = 60, message = "Name must be at most 60 characters long.")
		String name,

		@Schema(example = "Rooms, mess food, hostel fees and wardens.", nullable = true,
				description = "What belongs in this category. Also read by the AI classifier. Empty if left out.")
		@Size(max = 500, message = "Description must be at most 500 characters long.")
		String description) {

	public CreateCategoryRequest {
		name = name == null ? null : name.strip();
		description = description == null ? "" : description.strip();
	}

}
