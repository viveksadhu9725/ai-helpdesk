package io.github.viveksadhu9725.helpdesk.category;

import io.github.viveksadhu9725.helpdesk.category.dto.CategoryResponse;

/** Converts categories to API responses, so the entity never leaves the service layer. */
public final class CategoryMapper {

	private CategoryMapper() {
	}

	public static CategoryResponse toResponse(Category category) {
		return new CategoryResponse(category.getId(), category.getName(), category.getDescription(),
				category.isActive(), category.getCreatedAt(), category.getUpdatedAt());
	}

}
