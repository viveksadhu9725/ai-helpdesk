package io.github.viveksadhu9725.helpdesk.ticket;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.viveksadhu9725.helpdesk.common.error.ConflictException;
import io.github.viveksadhu9725.helpdesk.common.error.FieldViolation;
import io.github.viveksadhu9725.helpdesk.common.error.NotFoundException;
import io.github.viveksadhu9725.helpdesk.common.error.RequestValidationException;
import io.github.viveksadhu9725.helpdesk.common.error.UnauthorizedException;
import io.github.viveksadhu9725.helpdesk.common.web.PageResponse;
import io.github.viveksadhu9725.helpdesk.ticket.dto.CommentResponse;
import io.github.viveksadhu9725.helpdesk.ticket.dto.CreateCommentRequest;
import io.github.viveksadhu9725.helpdesk.user.User;
import io.github.viveksadhu9725.helpdesk.user.UserAccess;

/**
 * The conversation on a ticket. Customers write and read on their own tickets and never see internal
 * comments; staff (agents and admins) do both on every ticket. As in {@link TicketService}, the role
 * in the database counts, not the one in the access token.
 */
@Service
public class TicketCommentService {

	static final String CLOSED = "This ticket is closed, so it can't get any more comments.";

	static final String INTERNAL_NOT_ALLOWED = "Only agents and admins can write internal comments.";

	static final String COMMENT_NOT_FOUND = "Comment not found";

	private static final Logger log = LoggerFactory.getLogger(TicketCommentService.class);

	private final TicketCommentRepository comments;

	private final TicketRepository tickets;

	private final UserAccess userAccess;

	private final Clock clock;

	public TicketCommentService(TicketCommentRepository comments, TicketRepository tickets, UserAccess userAccess,
			Clock clock) {
		this.comments = comments;
		this.tickets = tickets;
		this.userAccess = userAccess;
		this.clock = clock;
	}

	/**
	 * Adds a comment and does what follows from it, all or nothing:
	 *
	 * <ul>
	 * <li>The first public comment by staff is the first response.</li>
	 * <li>The customer's comment moves a WAITING_ON_CUSTOMER ticket back to IN_PROGRESS.</li>
	 * <li>The ticket counts as updated, also after an internal comment.</li>
	 * </ul>
	 *
	 * <p>Unlike the changes in {@link TicketService}, this locks the ticket first. Two comments at the
	 * same moment don't contradict each other, so the second one waits and is saved too, instead of
	 * being refused after somebody typed it. It then sees the ticket as the first one left it.
	 *
	 * @throws UnauthorizedException if the caller no longer exists or is disabled
	 * @throws NotFoundException if there is no such ticket, or the caller may not see it
	 * @throws RequestValidationException if a customer asks for an internal comment
	 * @throws ConflictException if the ticket is closed
	 */
	@Transactional
	public CommentResponse create(long actorId, long ticketId, CreateCommentRequest request) {
		User author = userAccess.requireActiveUser(actorId);
		boolean staff = author.getRole().isStaff();
		Optional<Ticket> found = staff ? tickets.findByIdForUpdate(ticketId)
				: tickets.findByIdAndCustomerIdForUpdate(ticketId, actorId);
		Ticket ticket = found.orElseThrow(TicketCommentService::ticketNotFound);
		boolean internal = Boolean.TRUE.equals(request.internal());
		if (internal && !staff) {
			throw new RequestValidationException(List.of(new FieldViolation("internal", INTERNAL_NOT_ALLOWED)));
		}
		if (ticket.getStatus() == TicketStatus.CLOSED) {
			throw new ConflictException(CLOSED);
		}

		Instant now = clock.instant();
		TicketComment comment = comments.save(new TicketComment(ticket, author, request.body(), internal, now));
		if (!internal) {
			ticket.recordResponse(author, now);
		}
		boolean answered = !staff && ticket.getStatus() == TicketStatus.WAITING_ON_CUSTOMER;
		if (answered) {
			ticket.apply(TicketStateMachine.require(ticket.getStatus(), TicketStatus.IN_PROGRESS, TicketActor.SYSTEM),
					author, now);
		}
		ticket.touch(now);
		tickets.saveAndFlush(ticket);
		log.info("User {} added {} comment {} to ticket {}{}", actorId, internal ? "internal" : "public",
				comment.getId(), ticket.getNumber(), answered ? ", which is IN_PROGRESS again" : "");
		return TicketCommentMapper.toResponse(comment);
	}

	/**
	 * A page of the comments the caller may see. Customers get no internal ones, and the totals don't
	 * count them either.
	 *
	 * @throws UnauthorizedException if the caller no longer exists or is disabled
	 * @throws NotFoundException if there is no such ticket, or the caller may not see it
	 */
	@Transactional(readOnly = true)
	public PageResponse<CommentResponse> list(long actorId, long ticketId, Pageable pageable) {
		boolean staff = requireVisibleTicket(actorId, ticketId);
		return PageResponse.from(comments.findVisible(ticketId, staff, pageable), TicketCommentMapper::toResponse);
	}

	/**
	 * One comment.
	 *
	 * @throws UnauthorizedException if the caller no longer exists or is disabled
	 * @throws NotFoundException if the ticket or the comment does not exist, or the caller may not see
	 * it
	 */
	@Transactional(readOnly = true)
	public CommentResponse get(long actorId, long ticketId, long id) {
		boolean staff = requireVisibleTicket(actorId, ticketId);
		return comments.findVisibleById(ticketId, id, staff)
			.map(TicketCommentMapper::toResponse)
			.orElseThrow(() -> new NotFoundException(COMMENT_NOT_FOUND));
	}

	/** @return whether the caller is staff and may see internal comments */
	private boolean requireVisibleTicket(long actorId, long ticketId) {
		boolean staff = userAccess.requireActiveUser(actorId).getRole().isStaff();
		if (!(staff ? tickets.existsById(ticketId) : tickets.existsByIdAndCustomerId(ticketId, actorId))) {
			throw ticketNotFound();
		}
		return staff;
	}

	private static NotFoundException ticketNotFound() {
		return new NotFoundException(TicketService.NOT_FOUND);
	}

}
