package io.github.viveksadhu9725.helpdesk.ticket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.test.util.ReflectionTestUtils;

import io.github.viveksadhu9725.helpdesk.MutableClock;
import io.github.viveksadhu9725.helpdesk.category.Category;
import io.github.viveksadhu9725.helpdesk.category.CategoryRepository;
import io.github.viveksadhu9725.helpdesk.common.error.FieldViolation;
import io.github.viveksadhu9725.helpdesk.common.error.NotFoundException;
import io.github.viveksadhu9725.helpdesk.common.error.RequestValidationException;
import io.github.viveksadhu9725.helpdesk.common.error.UnauthorizedException;
import io.github.viveksadhu9725.helpdesk.settings.SettingsService;
import io.github.viveksadhu9725.helpdesk.sla.Priority;
import io.github.viveksadhu9725.helpdesk.sla.SlaDueTimes;
import io.github.viveksadhu9725.helpdesk.sla.SlaPolicyService;
import io.github.viveksadhu9725.helpdesk.ticket.dto.CreateTicketRequest;
import io.github.viveksadhu9725.helpdesk.ticket.dto.TicketResponse;
import io.github.viveksadhu9725.helpdesk.user.Role;
import io.github.viveksadhu9725.helpdesk.user.User;
import io.github.viveksadhu9725.helpdesk.user.UserAccess;
import io.github.viveksadhu9725.helpdesk.user.UserRepository;

/** Who may set what on a new ticket, and who may read which ticket. */
class TicketServiceTest {

	private static final Instant NOW = Instant.parse("2026-12-07T10:00:00Z");

	private static final String TITLE = "Wi-Fi is down";

	private static final String DESCRIPTION = "No network in the hostel since morning.";

	private final TicketRepository tickets = mock(TicketRepository.class);

	private final CategoryRepository categories = mock(CategoryRepository.class);

	private final UserRepository users = mock(UserRepository.class);

	private final SlaPolicyService slaPolicies = mock(SlaPolicyService.class);

	private final TicketService service = new TicketService(tickets, mock(TicketCommentRepository.class), categories,
			users, new UserAccess(users), slaPolicies, mock(SettingsService.class), new MutableClock(NOW));

	private final User customer = stored(10L, Role.CUSTOMER);

	@BeforeEach
	void setUp() {
		when(tickets.save(any(Ticket.class))).thenAnswer(invocation -> invocation.getArgument(0));
		// A different pair per priority, so a test notices when the wrong policy is used.
		when(slaPolicies.dueTimes(any(Priority.class), any(Instant.class))).thenAnswer(invocation -> {
			Priority priority = invocation.getArgument(0);
			Instant from = invocation.getArgument(1);
			return new SlaDueTimes(from.plus(Duration.ofHours(priority.ordinal() + 1)),
					from.plus(Duration.ofDays(priority.ordinal() + 1)));
		});
	}

	// --- create: customers ---

	@Test
	void aCustomerCreatesAnOpenMediumTicketForThemselves() {
		TicketResponse created = service.create(10L, request(null, null, null));

		assertThat(created.status()).isEqualTo(TicketStatus.OPEN);
		assertThat(created.priority()).isEqualTo(Priority.MEDIUM);
		assertThat(created.customer().id()).isEqualTo(10L);
		assertThat(created.category()).isNull();
		assertThat(created.assignee()).isNull();
	}

	@Test
	void titleAndDescriptionAreStoredTrimmed() {
		TicketResponse created = service.create(10L,
				new CreateTicketRequest("  " + TITLE + " \n", "\t" + DESCRIPTION + "  ", null, null, null));

		assertThat(created.title()).isEqualTo(TITLE);
		assertThat(created.description()).isEqualTo(DESCRIPTION);
	}

	@Test
	void aCustomerCannotSetPriorityOrCustomer() {
		List<FieldViolation> errors = createErrors(10L, request(null, Priority.URGENT, 10L));

		assertThat(errors).containsExactly(new FieldViolation("priority", TicketService.PRIORITY_NOT_ALLOWED),
				new FieldViolation("customerId", TicketService.CUSTOMER_NOT_ALLOWED));
	}

	// --- create: agents and admins ---

	@ParameterizedTest
	@EnumSource(value = Role.class, names = { "AGENT", "ADMIN" })
	void staffCreateATicketForACustomerWithAPriority(Role role) {
		stored(20L, role);

		TicketResponse created = service.create(20L, request(null, Priority.URGENT, 10L));

		assertThat(created.customer().id()).isEqualTo(10L);
		assertThat(created.priority()).isEqualTo(Priority.URGENT);
		assertThat(created.assignee()).isNull();
	}

	@Test
	void staffTicketsAreMediumUnlessAPriorityIsGiven() {
		stored(20L, Role.AGENT);

		assertThat(service.create(20L, request(null, null, 10L)).priority()).isEqualTo(Priority.MEDIUM);
	}

	@ParameterizedTest
	@EnumSource(value = Role.class, names = { "AGENT", "ADMIN" })
	void staffMustNameACustomer(Role role) {
		stored(20L, role);

		assertThat(createErrors(20L, request(null, null, null)))
			.containsExactly(new FieldViolation("customerId", TicketService.CUSTOMER_REQUIRED));
	}

	@Test
	void anUnknownCustomerIsRefused() {
		stored(20L, Role.AGENT);

		assertInvalidCustomer(99L);
	}

	@Test
	void anInactiveCustomerIsRefused() {
		stored(20L, Role.AGENT);
		customer.deactivate();

		assertInvalidCustomer(10L);
	}

	@ParameterizedTest
	@EnumSource(value = Role.class, names = { "AGENT", "ADMIN" })
	void aTicketCannotBelongToStaff(Role role) {
		stored(20L, Role.AGENT);
		stored(21L, role);

		assertInvalidCustomer(21L);
	}

	// --- create: category ---

	@Test
	void anActiveCategoryIsUsed() {
		storedCategory(3L);

		TicketResponse created = service.create(10L, request(3L, null, null));

		assertThat(created.category()).isEqualTo(new TicketResponse.CategoryRef(3L, "Technical"));
	}

	@Test
	void anInactiveCategoryIsRefused() {
		storedCategory(3L).deactivate();

		assertThat(createErrors(10L, request(3L, null, null)))
			.containsExactly(new FieldViolation("categoryId", TicketService.CATEGORY_INVALID));
	}

	@Test
	void anUnknownCategoryIsRefused() {
		assertThat(createErrors(10L, request(99L, null, null)))
			.containsExactly(new FieldViolation("categoryId", TicketService.CATEGORY_INVALID));
	}

	@Test
	void everyWrongFieldIsReportedAtOnce() {
		stored(20L, Role.AGENT);

		assertThat(createErrors(20L, request(99L, null, 99L))).extracting(FieldViolation::field)
			.containsExactlyInAnyOrder("customerId", "categoryId");
	}

	// --- create: due times ---

	@Test
	void dueTimesComeFromThePolicyOfThePriorityAndTheCreationTime() {
		stored(20L, Role.AGENT);

		TicketResponse created = service.create(20L, request(null, Priority.HIGH, 10L));

		assertThat(created.createdAt()).isEqualTo(NOW);
		assertThat(created.firstResponseDueAt()).isEqualTo(NOW.plus(Duration.ofHours(3)));
		assertThat(created.resolutionDueAt()).isEqualTo(NOW.plus(Duration.ofDays(3)));
	}

	// --- callers whose access ended after their token was issued ---

	@Test
	void aDeactivatedCallerCannotCreate() {
		customer.deactivate();

		assertThatExceptionOfType(UnauthorizedException.class)
			.isThrownBy(() -> service.create(10L, request(null, null, null)));
		verify(tickets, never()).save(any());
	}

	@Test
	void aDeactivatedCallerCannotRead() {
		customer.deactivate();

		assertThatExceptionOfType(UnauthorizedException.class).isThrownBy(() -> service.get(10L, 1001L));
		assertThatExceptionOfType(UnauthorizedException.class)
			.isThrownBy(() -> service.list(10L, TicketFilter.NONE, PageRequest.of(0, 20)));
		verifyNoInteractions(tickets);
	}

	// --- read ---

	@Test
	void aCustomerOnlyFindsTheirOwnTickets() {
		Ticket own = ticket();
		when(tickets.findByIdAndCustomerId(1001L, 10L)).thenReturn(Optional.of(own));

		assertThat(service.get(10L, 1001L).title()).isEqualTo(TITLE);
		assertThatExceptionOfType(NotFoundException.class).isThrownBy(() -> service.get(10L, 1002L))
			.withMessage(TicketService.NOT_FOUND);
	}

	@ParameterizedTest
	@EnumSource(value = Role.class, names = { "AGENT", "ADMIN" })
	void staffFindEveryTicket(Role role) {
		stored(20L, role);
		Ticket ticket = ticket();
		when(tickets.findWithDetailsById(1001L)).thenReturn(Optional.of(ticket));

		assertThat(service.get(20L, 1001L).customer().id()).isEqualTo(10L);
		assertThatExceptionOfType(NotFoundException.class).isThrownBy(() -> service.get(20L, 1002L));
	}

	@Test
	void theListIsSortedByTheMeaningOfTheField() {
		when(tickets.findAll(anyFilter(), any(Pageable.class))).thenReturn(new PageImpl<>(List.of(ticket())));

		var page = service.list(10L, TicketFilter.NONE, PageRequest.of(0, 20, Sort.by("priority")));

		assertThat(page.content()).hasSize(1);
		verify(tickets).findAll(anyFilter(), eq(PageRequest.of(0, 20, Sort.by("priorityRank"))));
	}

	@Test
	void everyFilterProblemIsReportedAtOnce() {
		TicketFilter everything = new TicketFilter(Set.of(), Set.of(), null, 20L, true, 10L, false, null, NOW,
				NOW.minusSeconds(1));

		RequestValidationException refused = catchThrowableOfType(RequestValidationException.class,
				() -> service.list(10L, everything, PageRequest.of(0, 20)));

		assertThat(refused.getErrors()).containsExactly(
				new FieldViolation("assigneeId", TicketService.FILTER_NOT_ALLOWED),
				new FieldViolation("unassigned", TicketService.FILTER_NOT_ALLOWED),
				new FieldViolation("customerId", TicketService.FILTER_NOT_ALLOWED),
				new FieldViolation("breached", TicketService.FILTER_NOT_ALLOWED),
				new FieldViolation("createdFrom", TicketService.PERIOD_REVERSED));
		verifyNoInteractions(tickets);
	}

	private static Specification<Ticket> anyFilter() {
		return any();
	}

	private void assertInvalidCustomer(long customerId) {
		assertThat(createErrors(20L, request(null, null, customerId)))
			.containsExactly(new FieldViolation("customerId", TicketService.CUSTOMER_INVALID));
	}

	/** The field errors of a refused create; nothing may have been saved. */
	private List<FieldViolation> createErrors(long actorId, CreateTicketRequest request) {
		RequestValidationException refused = catchThrowableOfType(RequestValidationException.class,
				() -> service.create(actorId, request));
		assertThat(refused).isNotNull();
		verify(tickets, never()).save(any());
		return refused.getErrors();
	}

	private static CreateTicketRequest request(Long categoryId, Priority priority, Long customerId) {
		return new CreateTicketRequest(TITLE, DESCRIPTION, categoryId, priority, customerId);
	}

	private Ticket ticket() {
		return new Ticket(TITLE, DESCRIPTION, Priority.LOW, null, customer, customer, NOW, new SlaDueTimes(NOW, NOW));
	}

	private User stored(long id, Role role) {
		User user = new User("user" + id + "@example.com", "hash", "User " + id, role);
		ReflectionTestUtils.setField(user, "id", id);
		when(users.findById(id)).thenReturn(Optional.of(user));
		return user;
	}

	private Category storedCategory(long id) {
		Category category = new Category("Technical", "");
		ReflectionTestUtils.setField(category, "id", id);
		when(categories.findByIdForShare(id)).thenReturn(Optional.of(category));
		return category;
	}

}
