package io.github.viveksadhu9725.helpdesk.ticket;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.viveksadhu9725.helpdesk.category.Category;
import io.github.viveksadhu9725.helpdesk.category.CategoryRepository;
import io.github.viveksadhu9725.helpdesk.common.error.ConflictException;
import io.github.viveksadhu9725.helpdesk.common.error.ForbiddenException;
import io.github.viveksadhu9725.helpdesk.common.error.NotFoundException;
import io.github.viveksadhu9725.helpdesk.common.error.UnauthorizedException;
import io.github.viveksadhu9725.helpdesk.settings.SettingKey;
import io.github.viveksadhu9725.helpdesk.settings.SettingsService;
import io.github.viveksadhu9725.helpdesk.sla.Priority;
import io.github.viveksadhu9725.helpdesk.sla.SlaPolicyService;
import io.github.viveksadhu9725.helpdesk.ticket.dto.AiClassificationResponse;
import io.github.viveksadhu9725.helpdesk.user.User;
import io.github.viveksadhu9725.helpdesk.user.UserAccess;

/**
 * The ticket's side of AI classification: it starts a round, stores what came back, and lets an agent
 * accept or reject it. Talking to the AI service is {@code ai}'s job; changing a ticket is this
 * package's, because only this package can change one.
 *
 * <p>A round of classification is deliberately <strong>three transactions</strong>, not one:
 *
 * <ol>
 * <li>{@link #startClassifying} writes {@code PENDING} and commits, <em>before</em> the call goes out.
 * If the application dies in the middle of a call, the ticket says so. With one transaction around
 * everything, a crash would leave {@code NONE} and "nobody ever asked" would be indistinguishable
 * from "asked, and something went wrong".</li>
 * <li>The call itself holds no transaction at all. It can take 25 seconds, and a database transaction
 * open for 25 seconds holds a connection and a row the whole time.</li>
 * <li>{@link #store} or {@link #markFailed} writes the outcome.</li>
 * </ol>
 *
 * <p>Between the first and the last, an agent may have changed the same ticket. The ticket carries a
 * version, so the last transaction either writes on top of what was true when it read, or fails; what
 * to do about that is decided by the caller, which is the only place that knows the suggestion can
 * simply be dropped.
 */
@Service
public class TicketClassificationService {

	static final String STAFF_ONLY = "Only agents and admins can work with the AI's suggestions.";

	static final String NOTHING_TO_DECIDE = "There is no AI suggestion waiting for a decision on this ticket.";

	static final String CATEGORY_GONE = "The suggested category is no longer available. "
			+ "Set the category by hand instead.";

	private static final Logger log = LoggerFactory.getLogger(TicketClassificationService.class);

	private final TicketRepository tickets;

	private final CategoryRepository categories;

	private final UserAccess userAccess;

	private final SlaPolicyService slaPolicies;

	private final SettingsService settings;

	private final Clock clock;

	public TicketClassificationService(TicketRepository tickets, CategoryRepository categories, UserAccess userAccess,
			SlaPolicyService slaPolicies, SettingsService settings, Clock clock) {
		this.tickets = tickets;
		this.categories = categories;
		this.userAccess = userAccess;
		this.slaPolicies = slaPolicies;
		this.settings = settings;
		this.clock = clock;
	}

	/**
	 * Marks a ticket as being classified and hands back the text to send, or nothing when there is no
	 * point asking.
	 *
	 * <p>There are three reasons not to ask, and all three are normal rather than errors: the ticket
	 * was deleted between the commit that created it and this thread getting to run; it is already
	 * resolved or closed, so a suggested category would be answering a question nobody has any more;
	 * or the AI has been asked about it before. That last one is what makes a loop impossible - a
	 * suggestion the system applies changes the ticket, which announces itself like any other change,
	 * and if that ever reached here again it would find the status is no longer {@code NONE}.
	 *
	 * @return the title and description to send, or empty if the AI should not be asked
	 */
	@Transactional
	public Optional<TicketText> startClassifying(long ticketId) {
		Ticket ticket = tickets.findById(ticketId).orElse(null);
		if (ticket == null) {
			log.debug("Ticket {} was gone before the AI could be asked about it", ticketId);
			return Optional.empty();
		}
		if (!ticket.getStatus().isActive()) {
			log.debug("Ticket {} is {} already, so the AI is not asked about it", ticketId, ticket.getStatus());
			return Optional.empty();
		}
		if (!ticket.startClassifying()) {
			log.debug("The AI has already been asked about ticket {} ({})", ticketId,
					ticket.getAiSuggestionStatus());
			return Optional.empty();
		}
		// Written and committed before the caller makes its call, which is the whole point of this
		// being a transaction of its own.
		tickets.saveAndFlush(ticket);
		return Optional.of(new TicketText(ticket.getTitle(), ticket.getDescription()));
	}

	/**
	 * Stores what the AI chose, and applies it when an admin has asked for that and the AI was sure
	 * enough.
	 *
	 * <p>Applying needs all three of: {@code ai.auto_apply_classification} switched on, no category
	 * chosen on the ticket already - nobody's own choice is overruled by a machine - and a confidence of
	 * at least {@link Ticket#CONFIDENT_ENOUGH_TO_APPLY} (0.85). The category and the priority are then
	 * changed with no actor, so the ticket's history says the system did it rather than blaming an agent
	 * for a decision they never made.
	 *
	 * <p>On top of those three there is a guard, not a condition: a suggested category that was
	 * switched off while the AI was thinking is stored but not applied, because an admin switching a
	 * category off means new tickets should not land in it. The suggestion then waits for an agent,
	 * who is told plainly that it can no longer be taken.
	 *
	 * @param categoryId one of the categories that were sent, or null when the AI found none that fits
	 * @throws org.springframework.dao.OptimisticLockingFailureException if somebody changed the ticket
	 * while the AI was working. Nothing is stored; see the class comment
	 */
	@Transactional
	public void store(long ticketId, Long categoryId, Priority priority, BigDecimal confidence) {
		Ticket ticket = pendingTicket(ticketId);
		if (ticket == null) {
			return;
		}
		Category suggested = categoryId == null ? null : categories.findByIdForShare(categoryId).orElse(null);
		if (categoryId != null && suggested == null) {
			// Only reachable if the row was deleted by hand: the foreign key is RESTRICT and a
			// category that any ticket refers to cannot be deleted through the API at all.
			log.warn("The AI suggested category {} for ticket {}, which no longer exists", categoryId, ticketId);
		}
		boolean hadNoCategory = ticket.getCategory() == null;
		boolean canBeApplied = suggested == null || suggested.isActive();
		Instant now = clock.instant();
		ticket.suggestClassification(suggested, priority, confidence, now);
		if (hadNoCategory && canBeApplied && ticket.isConfidentEnoughToApply()
				&& settings.getBoolean(SettingKey.AUTO_APPLY_CLASSIFICATION)) {
			apply(ticket, suggested, priority, null, now);
			log.info("Ticket {} was classified as category {} / {} and the suggestion was applied automatically",
					ticket.getNumber(), categoryId, priority);
		}
		else {
			log.info("Ticket {} was classified as category {} / {} with confidence {}, waiting for an agent",
					ticket.getNumber(), categoryId, priority, ticket.getAiConfidence());
		}
		tickets.saveAndFlush(ticket);
	}

	/**
	 * Notes that the AI was asked and could not answer, so that {@code PENDING} does not stay on the
	 * ticket for ever. Nothing else about the ticket changes.
	 *
	 * @throws org.springframework.dao.OptimisticLockingFailureException as {@link #store}
	 */
	@Transactional
	public void markFailed(long ticketId) {
		Ticket ticket = pendingTicket(ticketId);
		if (ticket == null) {
			return;
		}
		ticket.failClassification(clock.instant());
		tickets.saveAndFlush(ticket);
	}

	/**
	 * The suggestion on one ticket. {@code NONE} is an answer, not a 404.
	 *
	 * @throws UnauthorizedException if the caller no longer exists or is disabled
	 * @throws NotFoundException if there is no such ticket
	 * @throws ForbiddenException if the caller is a customer, including for their own ticket
	 */
	@Transactional(readOnly = true)
	public AiClassificationResponse get(long actorId, long ticketId) {
		return TicketMapper.toAiClassification(staffTicket(actorId, ticketId));
	}

	/**
	 * Puts the AI's category and priority on the ticket, as the agent who said so.
	 *
	 * <p>The category is read again with a shared lock, exactly as it is when a ticket is created with
	 * one, so that an admin cannot switch it off between this check and the save.
	 *
	 * @throws UnauthorizedException if the caller no longer exists or is disabled
	 * @throws NotFoundException if there is no such ticket
	 * @throws ForbiddenException if the caller is a customer
	 * @throws ConflictException if there is no suggestion waiting for a decision, if the ticket is
	 * closed, or if the suggested category has been switched off or deleted since
	 */
	@Transactional
	public AiClassificationResponse accept(long actorId, long ticketId) {
		User actor = userAccess.requireActiveUser(actorId);
		Ticket ticket = decidableTicket(actor, ticketId);
		Priority priority = ticket.getAiSuggestedPriority();
		Category category = acceptableCategory(ticket);
		Instant now = clock.instant();
		apply(ticket, category, priority, actor, now);
		log.info("User {} accepted the AI's suggestion on ticket {}: category {} / {}", actorId, ticket.getNumber(),
				category == null ? null : category.getId(), priority);
		return TicketMapper.toAiClassification(tickets.saveAndFlush(ticket));
	}

	/**
	 * Turns the suggestion down, keeping what was suggested so the ticket can still show it.
	 *
	 * <p>No history entry: nothing happened to the ticket. What was suggested and that it was turned
	 * down are both on the ticket itself, which is what the acceptance rate is counted from.
	 *
	 * @throws UnauthorizedException if the caller no longer exists or is disabled
	 * @throws NotFoundException if there is no such ticket
	 * @throws ForbiddenException if the caller is a customer
	 * @throws ConflictException if there is no suggestion waiting for a decision, or the ticket is
	 * closed
	 */
	@Transactional
	public AiClassificationResponse reject(long actorId, long ticketId) {
		User actor = userAccess.requireActiveUser(actorId);
		Ticket ticket = decidableTicket(actor, ticketId);
		ticket.rejectSuggestion();
		log.info("User {} rejected the AI's suggestion on ticket {}", actorId, ticket.getNumber());
		return TicketMapper.toAiClassification(tickets.saveAndFlush(ticket));
	}

	/**
	 * Applies a suggestion. The category and the priority are changed by the methods that already
	 * write {@code CATEGORY_CHANGED} and {@code PRIORITY_CHANGED}, so the history shows the two
	 * changes themselves and not only that a suggestion was taken.
	 *
	 * @param category null when there is nothing to change about it
	 * @param actor the agent who accepted it, or null when the system applied it by itself
	 */
	private void apply(Ticket ticket, Category category, Priority priority, User actor, Instant now) {
		if (category != null) {
			ticket.changeCategory(category, actor, now);
		}
		if (priority != ticket.getPriority()) {
			ticket.changePriority(priority, slaPolicies.dueTimes(priority, ticket.getCreatedAt()), actor, now);
		}
		ticket.acceptSuggestion(actor, now);
	}

	/**
	 * The ticket an agent may decide about, or the reason they may not.
	 *
	 * <p>A closed ticket is refused for the same reason every other change to one is: it is finished,
	 * and changing its category afterwards would quietly rewrite what the reports say about the month
	 * it was closed in.
	 */
	private Ticket decidableTicket(User actor, long ticketId) {
		Ticket ticket = staffTicket(actor, ticketId);
		if (!ticket.getAiSuggestionStatus().isOpenForDecision()) {
			throw new ConflictException(NOTHING_TO_DECIDE);
		}
		if (ticket.getStatus() == TicketStatus.CLOSED) {
			throw new ConflictException(TicketService.CLOSED);
		}
		return ticket;
	}

	private Ticket staffTicket(long actorId, long ticketId) {
		return staffTicket(userAccess.requireActiveUser(actorId), ticketId);
	}

	/**
	 * Customers may not see the AI's suggestions, not even on their own ticket: nobody has decided
	 * about them yet, and a customer reading "the AI thinks this is LOW" on a ticket an agent is about
	 * to call URGENT is a promise nobody made.
	 *
	 * <p>A customer is answered exactly as they are everywhere else, and in the same order as by
	 * {@link TicketEventService}: their own ticket gets the 403, and anything else - a ticket that
	 * does not exist and a ticket of somebody else's alike - gets the same 404. A 403 for another
	 * customer's ticket would answer the question "does ticket 1043 exist?" for anybody who asked.
	 */
	private Ticket staffTicket(User actor, long ticketId) {
		if (!actor.getRole().isStaff()) {
			if (!tickets.existsByIdAndCustomerId(ticketId, actor.getId())) {
				throw new NotFoundException(TicketService.NOT_FOUND);
			}
			throw new ForbiddenException(STAFF_ONLY);
		}
		return tickets.findWithAiSuggestionById(ticketId)
			.orElseThrow(() -> new NotFoundException(TicketService.NOT_FOUND));
	}

	/**
	 * The suggested category, locked against being changed until this transaction ends, or an error
	 * if it can no longer be used.
	 *
	 * @return null when the AI suggested no category, which is a suggestion an agent can still accept:
	 * it means "none of these fits", and accepting it sets the priority and closes the question
	 */
	private Category acceptableCategory(Ticket ticket) {
		Category suggested = ticket.getAiSuggestedCategory();
		if (suggested == null) {
			return null;
		}
		return categories.findByIdForShare(suggested.getId())
			.filter(Category::isActive)
			.orElseThrow(() -> new ConflictException(CATEGORY_GONE));
	}

	/** The ticket, if it is still waiting for the answer this is. Null, with a line in the log, if not. */
	private Ticket pendingTicket(long ticketId) {
		Ticket ticket = tickets.findById(ticketId).orElse(null);
		if (ticket == null) {
			log.warn("Ticket {} was gone before the AI's answer about it arrived", ticketId);
			return null;
		}
		if (ticket.getAiSuggestionStatus() != AiSuggestionStatus.PENDING) {
			// Nothing is overwritten: an agent may have decided about an earlier suggestion, and a
			// second answer arriving for one ticket means something started two rounds.
			log.warn("An AI answer arrived for ticket {}, which is {} and not waiting for one", ticketId,
					ticket.getAiSuggestionStatus());
			return null;
		}
		return ticket;
	}

	/** A ticket's own words, to send to the AI service. Not an entity, so nothing lazy travels with it. */
	public record TicketText(String title, String description) {
	}

}
