package io.github.viveksadhu9725.helpdesk.ticket;

import io.github.viveksadhu9725.helpdesk.ticket.dto.CommentResponse;
import io.github.viveksadhu9725.helpdesk.ticket.dto.CommentResponse.AuthorRef;

/** Converts comments to API responses, so the entity never leaves the service layer. */
final class TicketCommentMapper {

	private TicketCommentMapper() {
	}

	static CommentResponse toResponse(TicketComment comment) {
		return new CommentResponse(comment.getId(), comment.getBody(), comment.isInternal(), comment.getSource(),
				new AuthorRef(comment.getAuthor().getId(), comment.getAuthor().getFullName(), comment.getAuthorRole()),
				comment.getCreatedAt());
	}

}
