package io.github.viveksadhu9725.helpdesk.ticket;

import static io.github.viveksadhu9725.helpdesk.ticket.TicketActor.ADMIN;
import static io.github.viveksadhu9725.helpdesk.ticket.TicketActor.AGENT;
import static io.github.viveksadhu9725.helpdesk.ticket.TicketActor.OWNER;
import static io.github.viveksadhu9725.helpdesk.ticket.TicketActor.SYSTEM;
import static io.github.viveksadhu9725.helpdesk.ticket.TicketStatus.CLOSED;
import static io.github.viveksadhu9725.helpdesk.ticket.TicketStatus.IN_PROGRESS;
import static io.github.viveksadhu9725.helpdesk.ticket.TicketStatus.OPEN;
import static io.github.viveksadhu9725.helpdesk.ticket.TicketStatus.RESOLVED;
import static io.github.viveksadhu9725.helpdesk.ticket.TicketStatus.WAITING_ON_CUSTOMER;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import io.github.viveksadhu9725.helpdesk.common.error.InvalidStatusTransitionException;
import io.github.viveksadhu9725.helpdesk.ticket.TicketTransition.Effect;

/**
 * The ticket workflow. The table below is all of it: a step that is not listed does not exist.
 */
final class TicketStateMachine {

	private static final List<TicketTransition> TRANSITIONS = List.of(
			step(OPEN, IN_PROGRESS, Set.of(AGENT, ADMIN), Effect.ASSIGN_ACTOR_IF_UNASSIGNED),
			// The customer cancels the request.
			step(OPEN, CLOSED, Set.of(OWNER, ADMIN), Effect.SET_CLOSED_AT),
			step(IN_PROGRESS, WAITING_ON_CUSTOMER, Set.of(AGENT, ADMIN)),
			step(IN_PROGRESS, RESOLVED, Set.of(AGENT, ADMIN), Effect.SET_RESOLVED_AT),
			// SYSTEM: the customer answered.
			step(WAITING_ON_CUSTOMER, IN_PROGRESS, Set.of(AGENT, ADMIN, SYSTEM)),
			step(WAITING_ON_CUSTOMER, RESOLVED, Set.of(AGENT, ADMIN), Effect.SET_RESOLVED_AT),
			step(RESOLVED, IN_PROGRESS, Set.of(OWNER, AGENT, ADMIN), Effect.REOPEN),
			// The customer confirms the solution. SYSTEM: the customer did not react for some days.
			step(RESOLVED, CLOSED, Set.of(OWNER, ADMIN, SYSTEM), Effect.SET_CLOSED_AT));

	private TicketStateMachine() {
	}

	/**
	 * The step from one status to another.
	 *
	 * @throws InvalidStatusTransitionException if there is no such step, or not for this actor. The
	 * message lists where the actor can move the ticket instead.
	 */
	static TicketTransition require(TicketStatus from, TicketStatus to, TicketActor actor) {
		TicketTransition step = TRANSITIONS.stream()
			.filter(transition -> transition.from() == from && transition.to() == to)
			.findFirst()
			.orElse(null);
		if (step == null) {
			throw new InvalidStatusTransitionException(
					"A ticket can't go from " + from + " to " + to + ". " + alternatives(from, actor));
		}
		if (!step.actors().contains(actor)) {
			throw new InvalidStatusTransitionException(
					"You can't move a ticket from " + from + " to " + to + ". " + alternatives(from, actor));
		}
		return step;
	}

	private static String alternatives(TicketStatus from, TicketActor actor) {
		String allowed = TRANSITIONS.stream()
			.filter(transition -> transition.from() == from && transition.actors().contains(actor))
			.map(TicketTransition::to)
			.sorted()
			.map(TicketStatus::name)
			.collect(Collectors.joining(", "));
		return allowed.isEmpty() ? "From " + from + " you can't move it."
				: "From " + from + " you can move it to: " + allowed + ".";
	}

	private static TicketTransition step(TicketStatus from, TicketStatus to, Set<TicketActor> actors,
			Effect... effects) {
		return new TicketTransition(from, to, actors, Set.of(effects));
	}

}
