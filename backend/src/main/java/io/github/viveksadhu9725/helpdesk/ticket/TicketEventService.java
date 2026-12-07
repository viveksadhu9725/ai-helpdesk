package io.github.viveksadhu9725.helpdesk.ticket;

import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.viveksadhu9725.helpdesk.common.error.ForbiddenException;
import io.github.viveksadhu9725.helpdesk.common.error.NotFoundException;
import io.github.viveksadhu9725.helpdesk.common.error.UnauthorizedException;
import io.github.viveksadhu9725.helpdesk.common.web.PageResponse;
import io.github.viveksadhu9725.helpdesk.ticket.dto.TicketEventResponse;
import io.github.viveksadhu9725.helpdesk.user.UserAccess;

/** Reads the history of a ticket. Writing it is nobody's job to remember: see {@link TicketChangePublisher}. */
@Service
public class TicketEventService {

	static final String STAFF_ONLY = "Only agents and admins can read the history of a ticket.";

	private final TicketEventRepository events;

	private final TicketRepository tickets;

	private final UserAccess userAccess;

	public TicketEventService(TicketEventRepository events, TicketRepository tickets, UserAccess userAccess) {
		this.events = events;
		this.tickets = tickets;
		this.userAccess = userAccess;
	}

	/**
	 * A page of a ticket's history. Customers may not read it, not even for their own ticket: it also
	 * shows internal comments and who had the ticket when.
	 *
	 * @throws UnauthorizedException if the caller no longer exists or is disabled
	 * @throws NotFoundException if there is no such ticket, or the caller may not see it
	 * @throws ForbiddenException if the caller is the customer of this ticket
	 */
	@Transactional(readOnly = true)
	public PageResponse<TicketEventResponse> list(long actorId, long ticketId, Pageable pageable) {
		boolean staff = userAccess.requireActiveUser(actorId).getRole().isStaff();
		if (!(staff ? tickets.existsById(ticketId) : tickets.existsByIdAndCustomerId(ticketId, actorId))) {
			throw new NotFoundException(TicketService.NOT_FOUND);
		}
		if (!staff) {
			throw new ForbiddenException(STAFF_ONLY);
		}
		return PageResponse.from(events.findByTicketId(ticketId, pageable), TicketEventMapper::toResponse);
	}

}
