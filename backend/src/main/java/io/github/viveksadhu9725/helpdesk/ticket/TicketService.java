package io.github.viveksadhu9725.helpdesk.ticket;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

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
import io.github.viveksadhu9725.helpdesk.common.error.FieldViolation;
import io.github.viveksadhu9725.helpdesk.common.error.NotFoundException;
import io.github.viveksadhu9725.helpdesk.common.error.RequestValidationException;
import io.github.viveksadhu9725.helpdesk.common.error.UnauthorizedException;
import io.github.viveksadhu9725.helpdesk.common.web.PageResponse;
import io.github.viveksadhu9725.helpdesk.sla.Priority;
import io.github.viveksadhu9725.helpdesk.sla.SlaPolicyService;
import io.github.viveksadhu9725.helpdesk.ticket.dto.CreateTicketRequest;
import io.github.viveksadhu9725.helpdesk.ticket.dto.TicketResponse;
import io.github.viveksadhu9725.helpdesk.user.Role;
import io.github.viveksadhu9725.helpdesk.user.User;
import io.github.viveksadhu9725.helpdesk.user.UserAccess;
import io.github.viveksadhu9725.helpdesk.user.UserRepository;

/**
 * Creating and reading tickets. Customers only ever work with their own tickets; staff (agents and
 * admins) with all of them.
 *
 * <p>Every method first loads the caller from the database and uses the role stored there, not the
 * one in the access token: tickets are private, and a token still says AGENT for up to 15 minutes
 * after the agent was demoted or deactivated.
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

	private static final Logger log = LoggerFactory.getLogger(TicketService.class);

	private final TicketRepository tickets;

	private final CategoryRepository categories;

	private final UserRepository users;

	private final UserAccess userAccess;

	private final SlaPolicyService slaPolicies;

	private final Clock clock;

	public TicketService(TicketRepository tickets, CategoryRepository categories, UserRepository users,
			UserAccess userAccess, SlaPolicyService slaPolicies, Clock clock) {
		this.tickets = tickets;
		this.categories = categories;
		this.users = users;
		this.userAccess = userAccess;
		this.slaPolicies = slaPolicies;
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
		return TicketMapper.toResponse(ticket);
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
		Optional<Ticket> found = actor.getRole().isStaff() ? tickets.findWithDetailsById(id)
				: tickets.findByIdAndCustomerId(id, actorId);
		return found.map(TicketMapper::toResponse).orElseThrow(() -> new NotFoundException(NOT_FOUND));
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
		return PageResponse.from(page, TicketMapper::toResponse);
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
