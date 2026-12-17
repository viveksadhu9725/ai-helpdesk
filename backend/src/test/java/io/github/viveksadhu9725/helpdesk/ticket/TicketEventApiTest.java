package io.github.viveksadhu9725.helpdesk.ticket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import io.github.viveksadhu9725.helpdesk.IntegrationTest;
import io.github.viveksadhu9725.helpdesk.TestUsers;
import io.github.viveksadhu9725.helpdesk.ticket.dto.ChangeStatusRequest;
import io.github.viveksadhu9725.helpdesk.user.Role;
import io.github.viveksadhu9725.helpdesk.user.User;
import jakarta.persistence.EntityManagerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** What the history of a ticket records and who may read it, against a real database. */
@IntegrationTest
class TicketEventApiTest {

	private static final String URL = "/api/v1/tickets/";

	/** A request that works on an open, unassigned ticket, for every endpoint that changes tickets. */
	private static final Map<String, Function<TicketEventApiTest, MvcTestResult>> WRITES = Map.of(
			"POST /api/v1/tickets", test -> test.create(test.owner, Map.of()),
			"PATCH /api/v1/tickets/{id}", test -> test.send(HttpMethod.PATCH, test.owner, URL + test.ticketId,
					Map.of("title", "Wi-Fi is slow", "version", 0)),
			"POST /api/v1/tickets/{id}/status", test -> test.post(test.agentToken, "/status",
					Map.of("status", "IN_PROGRESS")),
			"POST /api/v1/tickets/{id}/assign", test -> test.post(test.agentToken, "/assign",
					Map.of("assigneeId", test.agent.getId())),
			"POST /api/v1/tickets/{id}/escalate", test -> test.post(test.owner, "/escalate",
					Map.of("reason", "The exam is tomorrow.")),
			"POST /api/v1/tickets/{ticketId}/comments", test -> test.post(test.owner, "/comments",
					Map.of("body", "Hello?")),
			"POST /api/v1/tickets/{ticketId}/ai/classification/accept", test -> {
				test.suggestSomething();
				return test.send(HttpMethod.POST, test.agentToken, URL + test.ticketId + "/ai/classification/accept",
						null);
			});

	/**
	 * The one endpoint that changes a ticket and deliberately writes no history: turning a suggestion
	 * down changes nothing about the ticket, only what the application still has to offer about it.
	 * Listed here rather than left out, so that {@link #everyEndpointThatChangesTicketsHasAnExample}
	 * still fails for an endpoint nobody has thought about.
	 */
	private static final Map<String, Function<TicketEventApiTest, MvcTestResult>> WRITES_WITHOUT_A_TRACE = Map.of(
			"POST /api/v1/tickets/{ticketId}/ai/classification/reject", test -> {
				test.suggestSomething();
				return test.send(HttpMethod.POST, test.agentToken, URL + test.ticketId + "/ai/classification/reject",
						null);
			});

	@Autowired
	private MockMvcTester mvc;

	@Autowired
	private TestUsers testUsers;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JsonMapper json;

	@Autowired
	private TransactionTemplate transactions;

	@Autowired
	private TicketService ticketService;

	@Autowired
	private TicketRepository tickets;

	@Autowired
	private EntityManagerFactory entityManagerFactory;

	@Autowired
	@Qualifier("requestMappingHandlerMapping")
	private RequestMappingHandlerMapping endpoints;

	private User customer;

	private User agent;

	private String owner;

	private String agentToken;

	/** An open ticket that was inserted with SQL, so its history starts empty. */
	private long ticketId;

	@BeforeEach
	void aTicketWithoutHistory() {
		customer = testUsers.create(Role.CUSTOMER);
		agent = testUsers.create(Role.AGENT);
		owner = testUsers.bearer(customer);
		agentToken = testUsers.bearer(agent);
		ticketId = ticket(Map.of());
	}

	// --- what is recorded ---

	@Test
	void creatingATicket() {
		JsonNode created = body(create(owner, Map.of()));

		assertHistory(created.get("id").asLong(), event("CREATED", customer, null, "OPEN"));
		assertThat(events(created.get("id").asLong()).get(0).get("createdAt")).isEqualTo(created.get("createdAt"));
	}

	@Test
	void creatingATicketForACustomerIsDoneByTheAgent() {
		JsonNode created = body(create(agentToken, Map.of("customerId", customer.getId(), "priority", "HIGH")));

		assertHistory(created.get("id").asLong(), event("CREATED", agent, null, "OPEN"));
	}

	@Test
	void changingTheStatus() {
		ticketId = ticket(Map.of("status", "IN_PROGRESS"));

		ok(post(agentToken, "/status", Map.of("status", "RESOLVED")));
		ok(post(owner, "/status", Map.of("status", "CLOSED")));

		assertHistory(ticketId, event("STATUS_CHANGED", agent, "IN_PROGRESS", "RESOLVED"),
				event("STATUS_CHANGED", customer, "RESOLVED", "CLOSED"));
	}

	/** Two facts, so two events: the history of the assignee has no gap. */
	@Test
	void startingAFreeTicketAlsoAssignsIt() {
		ok(post(agentToken, "/status", Map.of("status", "IN_PROGRESS", "note", "On it.")));

		assertHistory(ticketId, event("STATUS_CHANGED", agent, "OPEN", "IN_PROGRESS"),
				event("ASSIGNED", agent, null, named(agent)), event("COMMENTED", agent, null, "PUBLIC"));
	}

	@Test
	void assigningReassigningAndUnassigning() {
		User admin = testUsers.create(Role.ADMIN);
		String adminToken = testUsers.bearer(admin);

		ok(post(agentToken, "/assign", Map.of("assigneeId", agent.getId())));
		ok(post(adminToken, "/assign", Map.of("assigneeId", admin.getId())));
		ok(post(adminToken, "/assign", nobody()));
		ok(post(adminToken, "/assign", nobody()));

		assertHistory(ticketId, event("ASSIGNED", agent, null, named(agent)),
				event("ASSIGNED", admin, named(agent), named(admin)), event("ASSIGNED", admin, named(admin), null));
	}

	@Test
	void changingPriorityAndCategory() {
		long category = jdbc.queryForObject("select id from categories where name = 'Technical'", Long.class);

		ok(patch(agentToken, Map.of("priority", "URGENT", "categoryId", category, "version", 0)));
		// The same category again is no change.
		ok(patch(agentToken, Map.of("priority", "HIGH", "categoryId", category, "version", 1)));

		assertHistory(ticketId, event("CATEGORY_CHANGED", agent, null, "Technical (#" + category + ")"),
				event("PRIORITY_CHANGED", agent, "MEDIUM", "URGENT"),
				event("PRIORITY_CHANGED", agent, "URGENT", "HIGH"));
	}

	/** The history says that the text changed. The customer's words stay on the ticket. */
	@Test
	void editingTheText() {
		ok(patch(owner, Map.of("title", "A new title", "description", "A new description.", "version", 0)));
		ok(patch(owner, Map.of("title", "A new title", "description", "Another description.", "version", 1)));
		ok(patch(owner, Map.of("title", "A new title", "version", 2)));

		assertHistory(ticketId, event("FIELDS_CHANGED", customer, null, "title, description"),
				event("FIELDS_CHANGED", customer, null, "description"));
	}

	@Test
	void commenting() {
		ok(post(owner, "/comments", Map.of("body", "A secret text")), HttpStatus.CREATED);
		ok(post(agentToken, "/comments", Map.of("body", "A secret note", "internal", true)), HttpStatus.CREATED);

		assertHistory(ticketId, event("COMMENTED", customer, null, "PUBLIC"),
				event("COMMENTED", agent, null, "INTERNAL"));
	}

	/** The customer is the actor: without their answer nothing would have happened. */
	@Test
	void answeringWakesAWaitingTicket() {
		ticketId = ticket(Map.of("status", "WAITING_ON_CUSTOMER"));

		ok(post(owner, "/comments", Map.of("body", "Here is the photo.")), HttpStatus.CREATED);

		assertHistory(ticketId, event("COMMENTED", customer, null, "PUBLIC"),
				event("STATUS_CHANGED", customer, "WAITING_ON_CUSTOMER", "IN_PROGRESS"));
	}

	@Test
	void escalating() {
		ok(post(owner, "/escalate", Map.of("reason", "The exam is tomorrow.")));

		assertHistory(ticketId, event("ESCALATED", customer, null, null),
				event("PRIORITY_CHANGED", customer, "MEDIUM", "HIGH"));
	}

	@Test
	void escalatingAnUrgentTicketDoesNotChangeThePriority() {
		ticketId = ticket(Map.of("priority", "URGENT"));

		ok(post(owner, "/escalate", Map.of("reason", "The exam is tomorrow.")));

		assertHistory(ticketId, event("ESCALATED", customer, null, null));
	}

	// --- nothing is forgotten ---

	/** A new endpoint that changes tickets fails here until it has an example in WRITES. */
	@Test
	void everyEndpointThatChangesTicketsHasAnExample() {
		Set<String> writes = endpoints.getHandlerMethods()
			.keySet()
			.stream()
			.flatMap(mapping -> mapping.getMethodsCondition()
				.getMethods()
				.stream()
				.filter(method -> method != RequestMethod.GET)
				.flatMap(method -> mapping.getPatternValues().stream().map(path -> method + " " + path)))
			.filter(endpoint -> endpoint.contains(" /api/v1/tickets"))
			.collect(Collectors.toSet());

		assertThat(Stream.concat(WRITES.keySet().stream(), WRITES_WITHOUT_A_TRACE.keySet().stream()).toList())
			.containsExactlyInAnyOrderElementsOf(writes);
	}

	@Test
	void turningASuggestionDownIsNotSomethingThatHappenedToTheTicket() {
		long before = eventsInTheDatabase();

		MvcTestResult result = WRITES_WITHOUT_A_TRACE.get("POST /api/v1/tickets/{ticketId}/ai/classification/reject")
			.apply(this);

		assertThat(result).hasStatus2xxSuccessful();
		assertThat(eventsInTheDatabase()).isEqualTo(before);
	}

	/** A suggestion on the test's ticket, so that there is something to accept or turn down. */
	private void suggestSomething() {
		jdbc.update("""
				update tickets set ai_suggested_priority = 'HIGH', ai_confidence = 0.900,
				ai_classified_at = now(), ai_suggestion_status = 'SUGGESTED' where id = ?""", ticketId);
	}

	@ParameterizedTest
	@MethodSource("writes")
	void everyEndpointThatChangesTicketsLeavesATrace(String endpoint) {
		long before = eventsInTheDatabase();

		MvcTestResult result = WRITES.get(endpoint).apply(this);

		assertThat(result).hasStatus2xxSuccessful();
		assertThat(eventsInTheDatabase()).isGreaterThan(before);
	}

	/** Hibernate saves a changed entity at commit even if nobody calls save. That must leave a trace too. */
	@Test
	void aChangeThatNobodySavedExplicitlyIsRecorded() {
		transactions.executeWithoutResult(status -> tickets.findById(ticketId)
			.orElseThrow()
			.assignTo(agent, null, Instant.parse("2026-12-07T10:00:00Z")));

		assertHistory(ticketId, event("ASSIGNED", null, null, named(agent)));
	}

	/**
	 * Loaded in one transaction and saved in another, as a careless job would do it: Hibernate copies
	 * the columns to a fresh ticket, but not the noted changes. Better an error than a lost event.
	 */
	@Test
	void aTicketChangedOutsideItsTransactionCannotBeSaved() {
		Ticket detached = tickets.findById(ticketId).orElseThrow();
		detached.assignTo(agent, null, Instant.parse("2026-12-07T10:00:00Z"));

		assertThatExceptionOfType(RuntimeException.class).isThrownBy(() -> tickets.save(detached))
			.havingRootCause()
			.isInstanceOf(IllegalStateException.class)
			.withMessageContaining("history");

		assertThat(jdbc.queryForObject("select assignee_id from tickets where id = ?", Long.class, ticketId)).isNull();
	}

	// --- one transaction ---

	@Test
	void aChangeThatIsRolledBackLeavesNoEvent() {
		assertThatExceptionOfType(IllegalStateException.class)
			.isThrownBy(() -> transactions.executeWithoutResult(status -> {
				ticketService.changeStatus(agent.getId(), ticketId, inProgress());
				assertThat(storedTypes()).as("written before the commit").contains("STATUS_CHANGED");
				throw new IllegalStateException("Something fails later");
			}));

		assertThat(storedTypes()).isEmpty();
		assertThat(status()).isEqualTo("OPEN");
	}

	/** The other direction: no change without its event. */
	@Test
	void aChangeWhoseEventCannotBeWrittenDoesNotHappen() {
		jdbc.execute("alter table ticket_events add constraint no_more_events check (ticket_id <> " + ticketId + ")");
		try {
			assertThatExceptionOfType(DataIntegrityViolationException.class)
				.isThrownBy(() -> ticketService.changeStatus(agent.getId(), ticketId, inProgress()))
				.withMessageContaining("no_more_events");
		}
		finally {
			jdbc.execute("alter table ticket_events drop constraint no_more_events");
		}

		assertThat(status()).isEqualTo("OPEN");
		assertThat(storedTypes()).isEmpty();
	}

	@Test
	void aRefusedChangeLeavesNoEvent() {
		assertProblem(post(agentToken, "/status", Map.of("status", "CLOSED")), HttpStatus.CONFLICT,
				"INVALID_STATUS_TRANSITION");

		assertHistory(ticketId);
	}

	// --- reading ---

	@Test
	void anEventShowsWhoDidWhatAndWhen() {
		ok(post(agentToken, "/assign", Map.of("assigneeId", agent.getId())));

		JsonNode event = events(ticketId).get(0);

		assertThat(event.propertyNames()).containsExactlyInAnyOrder("id", "type", "actor", "oldValue", "newValue",
				"createdAt");
		assertThat(event.get("actor").propertyNames()).containsExactlyInAnyOrder("id", "fullName", "role");
		assertThat(event.get("actor").get("fullName").asString()).isEqualTo(agent.getFullName());
	}

	@Test
	void theSystemIsNobody() {
		insertEvent("SLA_BREACHED", null);

		assertThat(events(ticketId).get(0).get("actor").isNull()).isTrue();
	}

	@Test
	void theHistoryKeepsTheRoleSomeoneHadAtTheTime() {
		ok(post(agentToken, "/comments", Map.of("body", "We are on it.")), HttpStatus.CREATED);
		jdbc.update("update users set role = 'CUSTOMER' where id = ?", agent.getId());

		assertThat(events(ticketId).get(0).get("actor").get("role").asString()).isEqualTo("AGENT");
	}

	@Test
	void eventsArePagedOldestFirstUnlessAskedOtherwise() {
		Instant start = Instant.parse("2026-12-07T10:00:00Z");
		insertEvent("ESCALATED", agent.getId(), start.plusSeconds(2));
		insertEvent("CREATED", agent.getId(), start);
		insertEvent("ASSIGNED", agent.getId(), start.plusSeconds(1));

		assertThat(types("?size=2")).containsExactly("CREATED", "ASSIGNED");
		assertThat(types("?size=2&page=1")).containsExactly("ESCALATED");
		assertThat(types("?sort=createdAt,desc")).containsExactly("ESCALATED", "ASSIGNED", "CREATED");
		assertThat(ok(get(agentToken, eventsUrl() + "?size=2")).get("totalElements").asLong()).isEqualTo(3);
		assertProblem(get(agentToken, eventsUrl() + "?sort=type"), HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
		assertProblem(get(agentToken, eventsUrl() + "?page=0&page=1"), HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
	}

	@Test
	void moreEventsDoNotRunMoreQueries() {
		for (int i = 0; i < 11; i++) {
			insertEvent("COMMENTED", testUsers.create(Role.AGENT).getId());
		}

		// The caller, the ticket, the page with its actors, and the total.
		assertThat(statementsFor(eventsUrl() + "?size=2")).isEqualTo(4);
		assertThat(statementsFor(eventsUrl() + "?size=10")).isEqualTo(4);
	}

	// --- who ---

	@Test
	void agentsAndAdminsReadTheHistoryOfEveryTicket() {
		for (Role role : List.of(Role.AGENT, Role.ADMIN)) {
			ok(get(testUsers.bearer(role), eventsUrl()));
			assertProblem(get(testUsers.bearer(role), URL + "999999999/events"), HttpStatus.NOT_FOUND, "NOT_FOUND");
		}
	}

	@Test
	void customersDoNotReadTheHistoryNotEvenOfTheirOwnTicket() {
		assertProblem(get(owner, eventsUrl()), HttpStatus.FORBIDDEN, "FORBIDDEN");
		assertProblem(get(testUsers.bearer(Role.CUSTOMER), eventsUrl()), HttpStatus.NOT_FOUND, "NOT_FOUND");
	}

	@Test
	void theCurrentRoleCountsNotTheOneInTheToken() {
		jdbc.update("update users set role = 'CUSTOMER' where id = ?", agent.getId());
		assertProblem(get(agentToken, eventsUrl()), HttpStatus.NOT_FOUND, "NOT_FOUND");

		jdbc.update("update users set active = false where id = ?", agent.getId());
		assertProblem(get(agentToken, eventsUrl()), HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
		assertProblem(get(null, eventsUrl()), HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
	}

	// --- helpers ---

	private static Stream<String> writes() {
		return WRITES.keySet().stream().sorted();
	}

	private record Event(String type, Long actorId, String role, String oldValue, String newValue) {
	}

	private static Event event(String type, User actor, String oldValue, String newValue) {
		return actor == null ? new Event(type, null, null, oldValue, newValue)
				: new Event(type, actor.getId(), actor.getRole().name(), oldValue, newValue);
	}

	private static String named(User user) {
		return user.getFullName() + " (#" + user.getId() + ")";
	}

	/** The complete history, in order. */
	private void assertHistory(long id, Event... expected) {
		assertThat(events(id).valueStream().map(event -> {
			JsonNode actor = event.get("actor");
			return new Event(event.get("type").asString(), actor.isNull() ? null : actor.get("id").asLong(),
					actor.isNull() ? null : actor.get("role").asString(), text(event.get("oldValue")),
					text(event.get("newValue")));
		})).containsExactly(expected);
	}

	private static String text(JsonNode value) {
		return value.isNull() ? null : value.asString();
	}

	private JsonNode events(long id) {
		return ok(get(testUsers.bearer(Role.ADMIN), URL + id + "/events")).get("content");
	}

	private List<String> types(String query) {
		return ok(get(agentToken, eventsUrl() + query)).get("content")
			.valueStream()
			.map(event -> event.get("type").asString())
			.toList();
	}

	private String eventsUrl() {
		return URL + ticketId + "/events";
	}

	private List<String> storedTypes() {
		return jdbc.queryForList("select type from ticket_events where ticket_id = ? order by id", String.class,
				ticketId);
	}

	private long eventsInTheDatabase() {
		return jdbc.queryForObject("select count(*) from ticket_events", Long.class);
	}

	private String status() {
		return jdbc.queryForObject("select status from tickets where id = ?", String.class, ticketId);
	}

	private long ticket(Map<String, ?> columns) {
		return new TicketRows(jdbc).insert(customer.getId(), columns);
	}

	private void insertEvent(String type, Long actorId) {
		insertEvent(type, actorId, Instant.now());
	}

	private void insertEvent(String type, Long actorId, Instant at) {
		jdbc.update("insert into ticket_events (ticket_id, type, actor_id, actor_role, created_at) values (?, ?, ?, ?, ?)",
				ticketId, type, actorId, actorId == null ? null : "AGENT", Timestamp.from(at));
	}

	private static ChangeStatusRequest inProgress() {
		return new ChangeStatusRequest(TicketStatus.IN_PROGRESS, null, null);
	}

	private static Map<String, Object> nobody() {
		Map<String, Object> body = new HashMap<>();
		body.put("assigneeId", null);
		return body;
	}

	private MvcTestResult create(String token, Map<String, ?> more) {
		Map<String, Object> body = new HashMap<>(
				Map.of("title", "Wi-Fi is down", "description", "No network since morning."));
		body.putAll(more);
		return send(HttpMethod.POST, token, "/api/v1/tickets", body);
	}

	private MvcTestResult post(String token, String action, Map<String, ?> body) {
		return send(HttpMethod.POST, token, URL + ticketId + action, body);
	}

	private MvcTestResult patch(String token, Map<String, ?> body) {
		return send(HttpMethod.PATCH, token, URL + ticketId, body);
	}

	private MvcTestResult get(String token, String uri) {
		return send(HttpMethod.GET, token, uri, null);
	}

	private MvcTestResult send(HttpMethod method, String token, String uri, Map<String, ?> body) {
		var request = mvc.method(method).uri(uri);
		if (token != null) {
			request = request.header(HttpHeaders.AUTHORIZATION, token);
		}
		if (body != null) {
			request = request.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
		}
		return request.exchange();
	}

	private long statementsFor(String uri) {
		Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
		statistics.setStatisticsEnabled(true);
		try {
			statistics.clear();
			ok(get(agentToken, uri));
			return statistics.getPrepareStatementCount();
		}
		finally {
			statistics.setStatisticsEnabled(false);
		}
	}

	private JsonNode ok(MvcTestResult result) {
		return ok(result, HttpStatus.OK);
	}

	private JsonNode ok(MvcTestResult result, HttpStatus status) {
		assertThat(result).hasStatus(status);
		return body(result);
	}

	private JsonNode body(MvcTestResult result) {
		return json.readTree(result.getResponse().getContentAsByteArray());
	}

	private static void assertProblem(MvcTestResult result, HttpStatus status, String code) {
		assertThat(result).hasStatus(status).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(result).bodyJson().extractingPath("$.code").isEqualTo(code);
	}

}
