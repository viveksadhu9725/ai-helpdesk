package io.github.viveksadhu9725.helpdesk.common.web;

import java.util.List;
import java.util.function.Function;

import org.springframework.data.domain.Page;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * One page of a list, as every list endpoint returns it. My own record instead of Spring's
 * {@code Page} JSON, so the response shape is part of the API contract and can't change with a
 * Spring upgrade.
 *
 * @param page the page number, starting at 0
 * @param size the page size actually used (a requested size above the limit is capped)
 */
public record PageResponse<T>(
		List<T> content,
		@Schema(example = "0") int page,
		@Schema(example = "20") int size,
		@Schema(example = "42") long totalElements,
		@Schema(example = "3") int totalPages) {

	public PageResponse {
		content = List.copyOf(content);
	}

	/** Copies the page numbers and converts every element, for example an entity into its DTO. */
	public static <E, T> PageResponse<T> from(Page<E> page, Function<? super E, ? extends T> mapper) {
		List<T> content = page.getContent().stream().<T>map(mapper).toList();
		return new PageResponse<>(content, page.getNumber(), page.getSize(), page.getTotalElements(),
				page.getTotalPages());
	}

}
