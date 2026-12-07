package io.github.viveksadhu9725.helpdesk.ticket.dto;

import java.time.Instant;

import io.github.viveksadhu9725.helpdesk.ticket.CommentSource;
import io.github.viveksadhu9725.helpdesk.user.Role;
import io.swagger.v3.oas.annotations.media.Schema;

/** A comment as the API returns it. Customers only ever get public ones. */
public record CommentResponse(
		@Schema(example = "311")
		Long id,

		@Schema(example = "We are on it. The new receipt comes tomorrow.")
		String body,

		@Schema(description = "Whether only agents and admins can see it")
		boolean internal,

		CommentSource source,

		@Schema(nullable = true, description = "Null when the source is SYSTEM")
		AuthorRef author,

		Instant createdAt) {

	/** Without the email: customers see who answered them, not how to reach that person directly. */
	@Schema(name = "CommentAuthor")
	public record AuthorRef(@Schema(example = "3") Long id, @Schema(example = "Ravi Kumar") String fullName,
			@Schema(description = "The author's role when they wrote the comment") Role role) {
	}

}
