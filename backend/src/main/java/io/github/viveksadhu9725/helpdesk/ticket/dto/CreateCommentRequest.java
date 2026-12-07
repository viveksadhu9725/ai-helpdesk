package io.github.viveksadhu9725.helpdesk.ticket.dto;

import org.hibernate.validator.constraints.CodePointLength;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/** A new comment. Surrounding whitespace is removed before validation, so a blank text is too short. */
public record CreateCommentRequest(
		@Schema(example = "We are on it. The new receipt comes tomorrow.", minLength = 1, maxLength = 5000)
		@NotNull(message = "Comment is required.")
		@CodePointLength(min = 1, max = 5000, message = "Comment must be 1 to 5000 characters long.")
		@Pattern(regexp = CreateTicketRequest.STORABLE, message = "Comment must not contain invalid characters.")
		String body,

		@Schema(example = "false", nullable = true, description = "true hides the comment from the customer. Agents "
				+ "and admins only; a customer who sends true gets a 400.")
		Boolean internal) {

	public CreateCommentRequest {
		body = body == null ? null : body.strip();
	}

	/** Leaves out the text, so a request can be logged safely. */
	@Override
	public String toString() {
		return "CreateCommentRequest[internal=" + internal + "]";
	}

}
