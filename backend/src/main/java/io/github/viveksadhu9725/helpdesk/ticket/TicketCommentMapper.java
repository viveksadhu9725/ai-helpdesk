package io.github.viveksadhu9725.helpdesk.ticket;

import io.github.viveksadhu9725.helpdesk.ticket.dto.CommentResponse;
import io.github.viveksadhu9725.helpdesk.ticket.dto.CommentResponse.AuthorRef;
import io.github.viveksadhu9725.helpdesk.user.User;

/** Converts comments to API responses, so the entity never leaves the service layer. */
final class TicketCommentMapper {

	private TicketCommentMapper() {
	}

	static CommentResponse toResponse(TicketComment comment) {
		return new CommentResponse(comment.getId(), comment.getBody(), comment.isInternal(), comment.getSource(),
				author(comment), comment.getCreatedAt());
	}

	private static AuthorRef author(TicketComment comment) {
		User author = comment.getAuthor();
		return author == null ? null : new AuthorRef(author.getId(), author.getFullName(), comment.getAuthorRole());
	}

}
