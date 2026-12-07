package io.github.viveksadhu9725.helpdesk.ticket;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.PredicateSpecification;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.github.viveksadhu9725.helpdesk.category.Category;
import io.github.viveksadhu9725.helpdesk.category.CategoryRepository;
import io.github.viveksadhu9725.helpdesk.common.error.ConflictException;
import io.github.viveksadhu9725.helpdesk.common.error.FieldViolation;
import io.github.viveksadhu9725.helpdesk.common.error.ForbiddenException;
import io.github.viveksadhu9725.helpdesk.common.error.InvalidStatusTransitionException;
import io.github.viveksadhu9725.helpdesk.common.error.NotFoundException;
import io.github.viveksadhu9725.helpdesk.common.error.RequestValidationException;
import io.github.viveksadhu9725.helpdesk.common.error.UnauthorizedException;
import io.github.viveksadhu9725.helpdesk.common.web.PageResponse;
import io.github.viveksadhu9725.helpdesk.settings.SettingKey;
import io.github.viveksadhu9725.helpdesk.settings.SettingsService;
import io.github.viveksadhu9725.helpdesk.sla.Priority;
import io.github.viveksadhu9725.helpdesk.sla.SlaPolicyService;
import io.github.viveksadhu9725.helpdesk.ticket.dto.AssignTicketRequest;
import io.github.viveksadhu9725.helpdesk.ticket.dto.ChangeStatusRequest;
import io.github.viveksadhu9725.helpdesk.ticket.dto.CreateTicketRequest;
import io.github.viveksadhu9725.helpdesk.ticket.dto.EscalateTicketRequest;
import io.github.viveksadhu9725.helpdesk.ticket.dto.TicketResponse;
import io.github.viveksadhu9725.helpdesk.ticket.dto.UpdateTicketRequest;
import io.github.viveksadhu9725.helpdesk.user.Role;
import io.github.viveksadhu9725.helpdesk.user.User;
import io.github.viveksadhu9725.helpdesk.user.UserAccess;
import io.github.viveksadhu9725.helpdesk.user.UserRepository;

/**
 * Creating, reading and changing tickets. Customers only ever work with their own tickets; staff (agents and
 * admins) with all of them.
 *
 * <p>Every method first loads the caller from the database and uses the role stored there, not the
 * one in the access token: tickets are private, and a token still says AGENT for up to 15 minutes
 * after the agent was demoted or deactivated.
 *
 * <p>No change in this class locks the ticket it reads. If two requests change the same ticket at the same moment,
 * its version lets only the first one through; the other one gets a 409 and has changed nothing.
 */
@Service
public class TicketService {

	static final String NOT_FOUND = "Ticket not found";

	static final String PRIORITY_NOT_ALLOWED = "Only agents and admins can set the priority.";

	static final String CUSTOMER_NOT_ALLOWED = "Only agents and admins can create a ticket for a customer.";

	static final String CUSTOMER_REQUIRED = "Customer is required.";

	/** The same for unknown, disabled and non-customer users. */
	static final String CUSTOMER_INVALID = "Must be the id of an active customer.";

	static final String CATEGORY_INVALID = "Must be the id of an active category.";

	static final String FILTER_NOT_ALLOWED = "Only agents and admins can use this filter.";

	static final String UNASSIGNED_WITH_ASSIGNEE = "Can't be combined with assigneeId.";

	static final String PERIOD_REVERSED = "Must not be after createdTo.";

	static final String TOO_MANY_WORDS = "Search for at most " + TicketFilter.MAX_WORDS + " words.";

	static final String INTERNAL_WITHOUT_NOTE = "Only allowed together with a note.";

	static final String ASSIGN_STAFF_ONLY = "Only agents and admins can assign tickets.";

	static final String ASSIGN_SELF_ONLY = "Agents can only assign tickets to themselves or give back their own.";

	static final String ASSIGNEE_INVALID = "Must be the id of an active agent or admin.";

	static final String ALREADY_TAKEN = "This ticket is already assigned to someone else. An admin can reassign it.";

	static final String CLOSED = "A closed ticket can't be changed.";

	static final String TEXT_NOT_ALLOWED = "Only the customer can change this.";

	static final String CATEGORY_NOT_ALLOWED = "Only agents and admins can change the category.";

	static final String NO_LONGER_OPEN = "You can only edit a ticket while it is OPEN.";

	static final String ESCALATE_CUSTOMER_ONLY = "Only the customer can escalate a ticket.";

	static final String ALREADY_ESCALATED = "This ticket has already been escalated.";

	static final String ESCALATE_FINISHED = "A resolved or closed ticket can't be escalated.";

	private static final Logger log = LoggerFactory.getLogger(TicketService.class);

	private final TicketRepository tickets;

	private final TicketCommentRepository comments;

	private final CategoryRepository categories;

	private final UserRepository users;

	private final UserAccess userAccess;

	private final SlaPolicyService slaPolicies;

	private final SettingsService settings;

	private final Clock clock;

	public TicketService(TicketRepository tickets, TicketCommentRepository comments, CategoryRepository categories,
			UserRepository users, UserAccess userAccess, SlaPolicyService slaPolicies, SettingsService settings,
			Clock clock) {
		this.tickets = tickets;
		this.comments = comments;
		this.categories = categories;
		this.users = users;
		this.userAccess = userAccess;
		this.slaPolicies = slaPolicies;
		this.settings = settings;
		this.clock = clock;
	}

	/**
	 * Creates an open, unassigned ticket whose due times follow from its priority.
	 *
	 * <p>A customer's ticket is always their own and MEDIUM. Sending a priority or a customer is an
	 * error rather than ignored, so no customer believes their "URGENT" was accepted. Staff must
	 * name the customer and may choose the priority.
	 *
	 * @throws UnauthorizedException if the caller no longer exists or is disabled
	 * @throws RequestValidationException listing every field the caller may not set or whose value
	 * can't be used
	 */
	@Transactional
	public TicketResponse create(long actorId, CreateTicketRequest request) {
		User actor = userAccess.requireActiveUser(actorId);
		List<FieldViolation> errors = new ArrayList<>();
		if (!actor.getRole().isStaff() && request.priority() != null) {
			errors.add(new FieldViolation("priority", PRIORITY_NOT_ALLOWED));
		}
		User customer = customerFor(actor, request.customerId(), errors);
		Category category = activeCategory(request.categoryId(), errors);
		if (!errors.isEmpty()) {
			throw new RequestValidationException(errors);
		}

		Priority priority = request.priority() == null ? Priority.MEDIUM : request.priority();
		Instant now = clock.instant();
		Ticket ticket = tickets.save(new Ticket(request.title(), request.description(), priority, category, customer,
				now, slaPolicies.dueTimes(priority, now)));
		log.info("User {} created ticket {} for customer {} with priority {}", actorId, ticket.getNumber(),
				customer.getId(), priority);
		return TicketMapper.toResponse(ticket, 0);
	}

	/**
	 * One ticket. A customer asking for someone else's ticket gets the same answer as for one that
	 * does not exist, so ids can't be probed.
	 *
	 * @throws UnauthorizedException if the caller no longer exists or is disabled
	 * @throws NotFoundException if there is no such ticket, or the caller may not see it
	 */
	@Transactional(readOnly = true)
	public TicketResponse get(long actorId, long id) {
		User actor = userAccess.requireActiveUser(actorId);
		return toResponse(visibleTicket(actor, id), actor);
	}

	/**
	 * A page of the tickets that match the filter: out of all tickets for staff, out of their own
	 * for a customer.
	 *
	 * <p>Ids are not checked: an unknown category, customer or assignee gives an empty page. That
	 * way the tickets of a disabled customer, an inactive category or a former agent can still be
	 * found.
	 *
	 * @param pageable sorted by API field names (see {@link TicketSorting})
	 * @throws UnauthorizedException if the caller no longer exists or is disabled
	 * @throws RequestValidationException if a customer uses a filter for staff, or filters contradict
	 * each other
	 */
	@Transactional(readOnly = true)
	public PageResponse<TicketResponse> list(long actorId, TicketFilter filter, Pageable pageable) {
		User actor = userAccess.requireActiveUser(actorId);
		boolean staff = actor.getRole().isStaff();
		checkFilter(filter, staff);
		PredicateSpecification<Ticket> matching = TicketSpecifications.matching(filter);
		PredicateSpecification<Ticket> visible = staff ? matching
				: TicketSpecifications.hasCustomer(actorId).and(matching);
		Page<Ticket> page = tickets.findAll(Specification.where(visible), TicketSorting.toEntitySort(pageable));
		Map<Long, Long> commentCounts = commentCounts(page.getContent(), staff);
		return PageResponse.from(page,
				ticket -> TicketMapper.toResponse(ticket, commentCounts.getOrDefault(ticket.getId(), 0L)));
	}

	/**
	 * Moves a ticket to another status, as far as the {@link TicketStateMachine} allows it.
	 *
	 * <p>A status change by an agent or admin counts as a response to the customer. Customers can
	 * reopen a resolved ticket only for {@code ticket.reopen_window_days} days; staff always can.
	 *
	 * <p>A note is saved as a comment in the same transaction: either both happen or neither. That is
	 * also the only way to leave a last word while closing a ticket.
	 *
	 * @throws UnauthorizedException if the caller no longer exists or is disabled
	 * @throws NotFoundException if there is no such ticket, or the caller may not see it
	 * @throws RequestValidationException if a customer wants an internal note, or {@code internal} is
	 * true without a note
	 * @throws InvalidStatusTransitionException if the workflow does not allow the move, or the
	 * customer reopens too late
	 */
	@Transactional
	public TicketResponse changeStatus(long actorId, long id, ChangeStatusRequest request) {
		User actor = userAccess.requireActiveUser(actorId);
		Ticket ticket = visibleTicket(actor, id);
		boolean internal = Boolean.TRUE.equals(request.internal());
		checkNote(request.note(), internal, actor.getRole().isStaff());
		TicketStatus from = ticket.getStatus();
		TicketActor role = TicketActor.of(actor, ticket);
		TicketTransition step = TicketStateMachine.require(from, request.status(), role);
		Instant now = clock.instant();
		if (role == TicketActor.OWNER && step.effects().contains(TicketTransition.Effect.REOPEN)) {
			checkReopenWindow(ticket, now);
		}
		ticket.apply(step, actor, now);
		ticket.recordResponse(actor, now);
		// Before the note is written: a change that lost against another one ends here.
		tickets.saveAndFlush(ticket);
		if (request.note() != null) {
			comments.save(new TicketComment(ticket, actor, request.note(), internal, now));
		}
		log.info("User {} moved ticket {} from {} to {} (assignee: {}, note: {})", actorId, ticket.getNumber(), from,
				step.to(), ticket.getAssignee() == null ? null : ticket.getAssignee().getId(),
				request.note() == null ? "none" : internal ? "internal" : "public");
		return toResponse(ticket, actor);
	}

	/**
	 * Assigns a ticket, or unassigns it when {@code assigneeId} is null. The status stays as it is.
	 *
	 * <ul>
	 * <li>Admins assign to any active agent or admin, also when someone else has the ticket.</li>
	 * <li>Agents take a free ticket for themselves and give back their own. They can't take one from
	 * a colleague: of two agents who want the same ticket, the first one gets it.</li>
	 * <li>Asking for the current assignee changes nothing and succeeds.</li>
	 * <li>Nobody assigns a closed ticket.</li>
	 * </ul>
	 *
	 * @throws UnauthorizedException if the caller no longer exists or is disabled
	 * @throws NotFoundException if there is no such ticket, or the caller may not see it
	 * @throws ForbiddenException if the caller is a customer, or an agent assigning or unassigning
	 * someone else
	 * @throws RequestValidationException if the new assignee is not an active agent or admin
	 * @throws ConflictException if the ticket is closed, taken, or changed since the version sent
	 */
	@Transactional
	public TicketResponse assign(long actorId, long id, AssignTicketRequest request) {
		User actor = userAccess.requireActiveUser(actorId);
		Ticket ticket = visibleTicket(actor, id);
		Long current = ticket.getAssignee() == null ? null : ticket.getAssignee().getId();
		Long wanted = request.assigneeId();
		checkMayAssign(actor, current, wanted);
		if (ticket.getStatus() == TicketStatus.CLOSED) {
			throw new ConflictException(CLOSED);
		}
		if (Objects.equals(current, wanted)) {
			return toResponse(ticket, actor);
		}
		if (request.version() != null) {
			checkVersion(ticket, request.version());
		}
		if (actor.getRole() != Role.ADMIN && wanted != null && current != null) {
			throw new ConflictException(ALREADY_TAKEN);
		}
		ticket.assignTo(wanted == null ? null : activeStaff(wanted));
		TicketResponse changed = save(ticket, actor);
		log.info("User {} changed the assignee of ticket {} from {} to {}", actorId, ticket.getNumber(), current,
				wanted);
		return changed;
	}

	/**
	 * Changes single fields; null fields stay as they are. The customer edits title and description
	 * while the ticket is OPEN; agents and admins change priority and category until it is CLOSED. A
	 * new priority also means new due times, counted from the creation of the ticket with the current
	 * SLA policy.
	 *
	 * @throws UnauthorizedException if the caller no longer exists or is disabled
	 * @throws NotFoundException if there is no such ticket, or the caller may not see it
	 * @throws RequestValidationException listing every field the caller may not change, or an
	 * unusable category
	 * @throws ConflictException if the ticket changed since the version in the request, or its status
	 * no longer allows the change
	 */
	@Transactional
	public TicketResponse update(long actorId, long id, UpdateTicketRequest request) {
		User actor = userAccess.requireActiveUser(actorId);
		Ticket ticket = visibleTicket(actor, id);
		boolean staff = actor.getRole().isStaff();
		checkMayUpdate(staff, request);
		checkVersion(ticket, request.version());
		if (ticket.getStatus() == TicketStatus.CLOSED) {
			throw new ConflictException(CLOSED);
		}
		if (!staff && ticket.getStatus() != TicketStatus.OPEN) {
			throw new ConflictException(NO_LONGER_OPEN);
		}

		List<String> changes = new ArrayList<>();
		if (request.title() != null && !request.title().equals(ticket.getTitle())) {
			ticket.changeTitle(request.title());
			changes.add("title");
		}
		if (request.description() != null && !request.description().equals(ticket.getDescription())) {
			ticket.changeDescription(request.description());
			changes.add("description");
		}
		// The current category may have been deactivated since; sending it again is no change.
		Long categoryBefore = ticket.getCategory() == null ? null : ticket.getCategory().getId();
		if (request.categoryId() != null && !request.categoryId().equals(categoryBefore)) {
			List<FieldViolation> errors = new ArrayList<>();
			Category category = activeCategory(request.categoryId(), errors);
			if (!errors.isEmpty()) {
				throw new RequestValidationException(errors);
			}
			ticket.changeCategory(category);
			changes.add("category " + categoryBefore + " to " + category.getId());
		}
		Priority before = ticket.getPriority();
		if (request.priority() != null && request.priority() != before) {
			changePriority(ticket, request.priority(), clock.instant());
			changes.add("priority " + before + " to " + request.priority());
		}
		TicketResponse changed = save(ticket, actor);
		if (!changes.isEmpty()) {
			log.info("User {} changed ticket {}: {}", actorId, ticket.getNumber(), String.join(", ", changes));
		}
		return changed;
	}

	/**
	 * The customer says the ticket can't wait: one priority level up and new due times, counted from
	 * the creation of the ticket. An URGENT ticket keeps its priority and its due times. Once per
	 * ticket, and only while it is not resolved or closed.
	 *
	 * @throws UnauthorizedException if the caller no longer exists or is disabled
	 * @throws NotFoundException if there is no such ticket, or the caller may not see it
	 * @throws ForbiddenException if the caller is an agent or admin; they change the priority instead
	 * @throws ConflictException if it was escalated before, or is resolved or closed
	 */
	@Transactional
	public TicketResponse escalate(long actorId, long id, EscalateTicketRequest request) {
		User actor = userAccess.requireActiveUser(actorId);
		Ticket ticket = visibleTicket(actor, id);
		if (actor.getRole().isStaff()) {
			throw new ForbiddenException(ESCALATE_CUSTOMER_ONLY);
		}
		if (ticket.getStatus() == TicketStatus.RESOLVED || ticket.getStatus() == TicketStatus.CLOSED) {
			throw new ConflictException(ESCALATE_FINISHED);
		}
		if (ticket.getEscalatedAt() != null) {
			throw new ConflictException(ALREADY_ESCALATED);
		}
		Priority before = ticket.getPriority();
		Instant now = clock.instant();
		changePriority(ticket, before.oneLevelUp(), now);
		ticket.markEscalated(request.reason(), now);
		TicketResponse changed = save(ticket, actor);
		log.info("Customer {} escalated ticket {} from {} to {}", actorId, ticket.getNumber(), before,
				ticket.getPriority());
		return changed;
	}

	/** Customers get the same "not found" for someone else's ticket as for one that does not exist. */
	private Ticket visibleTicket(User actor, long id) {
		Optional<Ticket> found = actor.getRole().isStaff() ? tickets.findWithDetailsById(id)
				: tickets.findByIdAndCustomerId(id, actor.getId());
		return found.orElseThrow(() -> new NotFoundException(NOT_FOUND));
	}

	/** Writes now, not at commit, so the response has the new version and {@code updatedAt}. */
	private TicketResponse save(Ticket ticket, User actor) {
		return toResponse(tickets.saveAndFlush(ticket), actor);
	}

	private TicketResponse toResponse(Ticket ticket, User actor) {
		long commentCount = commentCounts(List.of(ticket), actor.getRole().isStaff()).getOrDefault(ticket.getId(), 0L);
		return TicketMapper.toResponse(ticket, commentCount);
	}

	/** Comments per ticket id, in one query for all of them. Internal ones count only for staff. */
	private Map<Long, Long> commentCounts(List<Ticket> page, boolean staff) {
		if (page.isEmpty()) {
			return Map.of();
		}
		return comments.countVisible(page.stream().map(Ticket::getId).toList(), staff)
			.stream()
			.collect(Collectors.toMap(TicketCommentRepository.CommentCount::ticketId,
					TicketCommentRepository.CommentCount::comments));
	}

	private static void checkNote(String note, boolean internal, boolean staff) {
		if (internal && !staff) {
			throw new RequestValidationException(
					List.of(new FieldViolation("internal", TicketCommentService.INTERNAL_NOT_ALLOWED)));
		}
		if (internal && note == null) {
			throw new RequestValidationException(List.of(new FieldViolation("internal", INTERNAL_WITHOUT_NOTE)));
		}
	}

	private static void checkVersion(Ticket ticket, long version) {
		if (ticket.getVersion() != version) {
			throw new ConflictException(ConflictException.CHANGED_MEANWHILE);
		}
	}

	private void checkReopenWindow(Ticket ticket, Instant now) {
		int days = settings.getInt(SettingKey.REOPEN_WINDOW_DAYS);
		if (now.isAfter(ticket.getResolvedAt().plus(Duration.ofDays(days)))) {
			throw new InvalidStatusTransitionException("A ticket can only be reopened within " + days
					+ (days == 1 ? " day" : " days") + " after it was resolved. Please create a new ticket instead.");
		}
	}

	private static void checkMayAssign(User actor, Long current, Long wanted) {
		if (!actor.getRole().isStaff()) {
			throw new ForbiddenException(ASSIGN_STAFF_ONLY);
		}
		Long affected = wanted == null ? current : wanted;
		if (actor.getRole() != Role.ADMIN && affected != null && !affected.equals(actor.getId())) {
			throw new ForbiddenException(ASSIGN_SELF_ONLY);
		}
	}

	private User activeStaff(long id) {
		return users.findById(id)
			.filter(user -> user.isActive() && user.getRole().isStaff())
			.orElseThrow(() -> new RequestValidationException(
					List.of(new FieldViolation("assigneeId", ASSIGNEE_INVALID))));
	}

	private static void checkMayUpdate(boolean staff, UpdateTicketRequest request) {
		List<FieldViolation> errors = new ArrayList<>();
		if (staff && request.title() != null) {
			errors.add(new FieldViolation("title", TEXT_NOT_ALLOWED));
		}
		if (staff && request.description() != null) {
			errors.add(new FieldViolation("description", TEXT_NOT_ALLOWED));
		}
		if (!staff && request.priority() != null) {
			errors.add(new FieldViolation("priority", PRIORITY_NOT_ALLOWED));
		}
		if (!staff && request.categoryId() != null) {
			errors.add(new FieldViolation("categoryId", CATEGORY_NOT_ALLOWED));
		}
		if (!errors.isEmpty()) {
			throw new RequestValidationException(errors);
		}
	}

	/** The same priority again keeps the due times, even if the SLA policy has changed since. */
	private void changePriority(Ticket ticket, Priority priority, Instant now) {
		if (priority != ticket.getPriority()) {
			ticket.changePriority(priority, slaPolicies.dueTimes(priority, ticket.getCreatedAt()), now);
		}
	}

	private static void checkFilter(TicketFilter filter, boolean staff) {
		List<FieldViolation> errors = new ArrayList<>();
		if (!staff) {
			refuseIfSet("assigneeId", filter.assigneeId(), errors);
			refuseIfSet("unassigned", filter.unassigned(), errors);
			refuseIfSet("customerId", filter.customerId(), errors);
			refuseIfSet("breached", filter.breached(), errors);
		}
		else if (filter.assigneeId() != null && Boolean.TRUE.equals(filter.unassigned())) {
			errors.add(new FieldViolation("unassigned", UNASSIGNED_WITH_ASSIGNEE));
		}
		if (filter.createdFrom() != null && filter.createdTo() != null
				&& filter.createdFrom().isAfter(filter.createdTo())) {
			errors.add(new FieldViolation("createdFrom", PERIOD_REVERSED));
		}
		if (filter.words().size() > TicketFilter.MAX_WORDS) {
			errors.add(new FieldViolation("q", TOO_MANY_WORDS));
		}
		if (!errors.isEmpty()) {
			throw new RequestValidationException(errors);
		}
	}

	private static void refuseIfSet(String field, Object value, List<FieldViolation> errors) {
		if (value != null) {
			errors.add(new FieldViolation(field, FILTER_NOT_ALLOWED));
		}
	}

	/** Who the new ticket belongs to. Adds an error when the caller sent an id they may not or can't use. */
	private User customerFor(User actor, Long customerId, List<FieldViolation> errors) {
		if (!actor.getRole().isStaff()) {
			if (customerId != null) {
				errors.add(new FieldViolation("customerId", CUSTOMER_NOT_ALLOWED));
			}
			return actor;
		}
		if (customerId == null) {
			errors.add(new FieldViolation("customerId", CUSTOMER_REQUIRED));
			return null;
		}
		User customer = users.findById(customerId).orElse(null);
		if (customer == null || !customer.isActive() || customer.getRole() != Role.CUSTOMER) {
			errors.add(new FieldViolation("customerId", CUSTOMER_INVALID));
		}
		return customer;
	}

	/**
	 * The chosen category, or null when none was chosen. Adds an error when it can't be used. The
	 * row stays locked against changes until the ticket is saved, so an admin can't deactivate or
	 * delete the category in between.
	 */
	private Category activeCategory(Long categoryId, List<FieldViolation> errors) {
		if (categoryId == null) {
			return null;
		}
		Category category = categories.findByIdForShare(categoryId).orElse(null);
		if (category == null || !category.isActive()) {
			errors.add(new FieldViolation("categoryId", CATEGORY_INVALID));
		}
		return category;
	}

}
