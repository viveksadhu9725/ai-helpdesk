package io.github.viveksadhu9725.helpdesk.notification;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Collectors;

import io.github.viveksadhu9725.helpdesk.ticket.SlaDeadline;
import io.github.viveksadhu9725.helpdesk.ticket.TicketAction;
import io.github.viveksadhu9725.helpdesk.ticket.TicketStatus;
import io.github.viveksadhu9725.helpdesk.user.Role;

/**
 * Who is told what when something happens to a ticket. This class is all of it; the same table for
 * readers is in {@code docs/API.md}.
 *
 * <ul>
 * <li>Nobody is told about what they did themselves.</li>
 * <li>One action is at most one notification for each person: the first rule that fits.</li>
 * <li>Disabled users are not told anything, and only agents and admins hear what is for the team.</li>
 * </ul>
 */
final class NotificationRules {

	/** A notification that is not saved yet. */
	record Draft(Person recipient, NotificationType type, String message) {
	}

	private final TicketAction action;

	private final String ticket;

	private final Person actor;

	private final Person assignee;

	/**
	 * @param ticket its number
	 * @param people by id: whoever did it, the customer, the assignee and all admins
	 */
	private NotificationRules(TicketAction action, String ticket, Map<Long, Person> people) {
		this.action = action;
		this.ticket = ticket;
		this.actor = action.actorId() == null ? null : people.get(action.actorId());
		this.assignee = action.assigneeId() == null ? null : people.get(action.assigneeId());
	}

	static List<Draft> apply(TicketAction action, String ticket, long customerId, Map<Long, Person> people) {
		NotificationRules rules = new NotificationRules(action, ticket, people);
		List<Draft> drafts = new ArrayList<>();
		// By id, so that everybody is in the same order every time.
		for (Person person : new TreeMap<>(people).values()) {
			if (!person.active() || (action.actorId() != null && action.actorId() == person.id())) {
				continue;
			}
			Optional<Draft> draft = Optional.empty();
			if (person.role().isStaff()) {
				draft = rules.forTeam(person);
			}
			if (draft.isEmpty() && person.id() == customerId) {
				draft = rules.forCustomer(person);
			}
			draft.ifPresent(drafts::add);
		}
		return drafts;
	}

	private Optional<Draft> forCustomer(Person customer) {
		TicketStatus status = action.newStatus().orElse(null);
		if (status == TicketStatus.RESOLVED) {
			return tell(customer, NotificationType.TICKET_RESOLVED, actorName() + " resolved your ticket " + ticket + ".");
		}
		if (status == TicketStatus.CLOSED && actor == null) {
			return tell(customer, NotificationType.TICKET_AUTO_CLOSED,
					"Your ticket " + ticket + " was closed, because we have not heard from you.");
		}
		if (status == TicketStatus.CLOSED) {
			return tell(customer, NotificationType.TICKET_CLOSED, actorName() + " closed your ticket " + ticket + ".");
		}
		if (status == TicketStatus.WAITING_ON_CUSTOMER) {
			return tell(customer, NotificationType.TICKET_WAITING,
					actorName() + " needs your answer on ticket " + ticket + ".");
		}
		if (action.hasTeamReply()) {
			return tell(customer, NotificationType.TEAM_REPLIED, actorName() + " replied to your ticket " + ticket + ".");
		}
		if (status == TicketStatus.IN_PROGRESS) {
			return tell(customer, NotificationType.TICKET_IN_PROGRESS,
					actorName() + " is working on your ticket " + ticket + ".");
		}
		if (action.isAssigned() && assignee != null) {
			return tell(customer, NotificationType.AGENT_ASSIGNED,
					assignee.fullName() + " is now looking after your ticket " + ticket + ".");
		}
		return action.priorityRaisedBySystem()
			.flatMap(priority -> tell(customer, NotificationType.PRIORITY_RAISED,
					"The priority of your ticket " + ticket + " was raised to " + priority + "."));
	}

	/** For the assignee, and for admins who have to step in. */
	private Optional<Draft> forTeam(Person person) {
		boolean hasTicket = assignee != null && assignee.id() == person.id();
		boolean admin = person.role() == Role.ADMIN;
		// An assignee who left the team can't do anything about it.
		boolean nobodyHasTicket = assignee == null || !assignee.isActiveStaff();
		if (hasTicket && action.isAssigned()) {
			return tell(person, NotificationType.ASSIGNED_TO_YOU,
					actorName() + " assigned ticket " + ticket + " to you.");
		}
		if ((hasTicket || admin) && action.isEscalatedByCustomer()) {
			return tell(person, NotificationType.CUSTOMER_ESCALATED, actorName() + " escalated ticket " + ticket + ".");
		}
		if ((hasTicket || (admin && nobodyHasTicket)) && !action.missedDeadlines().isEmpty()) {
			return tell(person, NotificationType.DEADLINE_MISSED, "Ticket " + ticket + " has missed "
					+ action.missedDeadlines().stream().map(NotificationRules::name).collect(Collectors.joining(" and "))
					+ ".");
		}
		if (hasTicket && action.isReopened()) {
			return tell(person, NotificationType.TICKET_REOPENED, actorName() + " reopened ticket " + ticket + ".");
		}
		if (hasTicket && action.hasCustomerReply()) {
			return tell(person, NotificationType.CUSTOMER_REPLIED, actorName() + " replied to ticket " + ticket + ".");
		}
		if (hasTicket && action.hasInternalNote()) {
			return tell(person, NotificationType.INTERNAL_NOTE,
					actorName() + " added an internal note to ticket " + ticket + ".");
		}
		return Optional.empty();
	}

	private static String name(SlaDeadline deadline) {
		return switch (deadline) {
			case FIRST_RESPONSE -> "its first response deadline";
			case RESOLUTION -> "its resolution deadline";
		};
	}

	private String actorName() {
		return actor == null ? "The system" : actor.fullName();
	}

	/** On one line: people choose their own name, and the message is also the subject of an email. */
	private static Optional<Draft> tell(Person recipient, NotificationType type, String message) {
		return Optional.of(new Draft(recipient, type, NotificationEmail.oneLine(message)));
	}

}
