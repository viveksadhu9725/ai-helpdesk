package io.github.viveksadhu9725.helpdesk.category.dto;

import java.time.Instant;

import io.swagger.v3.oas.annotations.media.Schema;

/** A ticket category as the API returns it. */
public record CategoryResponse(
		@Schema(example = "2")
		Long id,

		@Schema(example = "Billing / Fees")
		String name,

		@Schema(example = "Tuition and other fees, payments, receipts, refunds, scholarships and fee deadlines.")
		String description,

		@Schema(description = "Inactive categories can't be chosen for new tickets")
		boolean active,

		Instant createdAt,

		Instant updatedAt) {
}
