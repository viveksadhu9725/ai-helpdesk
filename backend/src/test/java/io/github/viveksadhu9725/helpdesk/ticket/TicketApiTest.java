package io.github.viveksadhu9725.helpdesk.ticket;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import io.github.viveksadhu9725.helpdesk.IntegrationTest;
import io.github.viveksadhu9725.helpdesk.TestUsers;
import io.github.viveksadhu9725.helpdesk.user.Role;
import io.github.viveksadhu9725.helpdesk.user.User;
import jakarta.persistence.EntityManagerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Tickets through the real security filter chain and a real database. Tests share the database, so
 * each one uses its own customers and never counts on the full list being empty.
 */
@IntegrationTest
class TicketApiTest {

	private static final String URL = "/api/v1/tickets";

	private static final String TITLE = "Wi-Fi is down";

	private static final String DESCRIPTION = "No network in the hostel since morning.";

	@Autowired
	private MockMvcTester mvc;

	@Autowired
	private TestUsers testUsers;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JsonMapper json;

	@Autowired
	private EntityManagerFactory entityManagerFactory;

	// --- create ---

	@Test
	void aCustomerCreatesATicketAndReadsItAtItsLocation() {
		User customer = testUsers.create(Role.CUSTOMER);
		String token = testUsers.bearer(customer);
		long categoryId = newCategory();

		var result = post(token, Map.of("title", "  " + TITLE + " ", "description", DESCRIPTION + "\n", "categoryId",
				categoryId));

		assertThat(result).hasStatus(HttpStatus.CREATED);
		JsonNode created = body(result);
		long id = created.get("id").asLong();
		assertThat(created.get("number").asString()).isEqualTo("HD-" + id);
		assertThat(created.get("title").asString()).isEqualTo(TITLE);
		assertThat(created.get("description").asString()).isEqualTo(DESCRIPTION);
		assertThat(created.get("status").asString()).isEqualTo("OPEN");
		assertThat(created.get("priority").asString()).isEqualTo("MEDIUM");
		assertThat(created.get("category").get("id").asLong()).isEqualTo(categoryId);
		assertThat(created.get("category").get("name").asString()).startsWith("Ticket test");
		assertThat(created.get("customer").get("id").asLong()).isEqualTo(customer.getId());
		assertThat(created.get("customer").get("fullName").asString()).isEqualTo("Test User");
		assertThat(created.get("customer").get("email").asString()).isEqualTo(customer.getEmail());
		assertThat(created.get("version").asLong()).isZero();

		assertThat(result).hasHeader(HttpHeaders.LOCATION, URL + "/" + id);
		var read = get(token, result.getResponse().getHeader(HttpHeaders.LOCATION));
		assertThat(read).hasStatusOk();
		assertThat(body(read)).isEqualTo(created);
	}

	@Test
	void theResponseHasExactlyTheDocumentedFields() {
		JsonNode created = body(post(testUsers.bearer(Role.CUSTOMER), valid()));

		assertThat(created.propertyNames()).containsExactlyInAnyOrder("id", "number", "title", "description",
				"status", "priority", "category", "customer", "assignee", "firstResponseDueAt", "resolutionDueAt",
				"firstRespondedAt", "resolvedAt", "closedAt", "firstResponseBreached", "resolutionBreached",
				"escalatedAt", "escalationReason", "commentCount", "createdAt", "updatedAt", "version");
		assertThat(created.get("customer").propertyNames()).containsExactlyInAnyOrder("id", "fullName", "email");
		for (String unset : List.of("category", "assignee", "firstRespondedAt", "resolvedAt", "closedAt", "escalatedAt",
				"escalationReason")) {
			assertThat(created.get(unset).isNull()).as(unset).isTrue();
		}
		assertThat(created.get("firstResponseBreached").asBoolean()).isFalse();
		assertThat(created.get("resolutionBreached").asBoolean()).isFalse();
	}

	@Test
	void dueTimesAreTheCreationTimePlusTheMinutesOfThePolicy() {
		User customer = testUsers.create(Role.CUSTOMER);

		JsonNode medium = body(post(testUsers.bearer(customer), valid()));
		JsonNode urgent = body(post(testUsers.bearer(Role.AGENT),
				valid(Map.of("customerId", customer.getId(), "priority", "URGENT"))));

		assertDueTimesMatchPolicy(medium, "MEDIUM");
		assertDueTimesMatchPolicy(urgent, "URGENT");
	}

	@Test
	void agentsAndAdminsCreateTicketsForACustomerWhoThenSeesThem() {
		for (Role role : List.of(Role.AGENT, Role.ADMIN)) {
			User customer = testUsers.create(Role.CUSTOMER);

			var result = post(testUsers.bearer(role),
					valid(Map.of("customerId", customer.getId(), "priority", "HIGH")));

			assertThat(result).hasStatus(HttpStatus.CREATED);
			assertThat(body(result).get("priority").asString()).isEqualTo("HIGH");
			assertThat(ids(get(testUsers.bearer(customer), URL))).containsExactly(body(result).get("id").asLong());
		}
	}

	@Test
	void aCustomerSendingPriorityOrCustomerIdIsAValidationError() {
		User customer = testUsers.create(Role.CUSTOMER);
		String token = testUsers.bearer(customer);

		assertFieldErrors(post(token, valid(Map.of("priority", "LOW"))), "priority");
		assertFieldErrors(post(token, valid(Map.of("customerId", customer.getId()))), "customerId");
		assertThat(ids(get(token, URL))).isEmpty();
	}

	@Test
	void agentsMustNameAnActiveCustomer() {
		String agent = testUsers.bearer(Role.AGENT);
		User inactive = testUsers.create(Role.CUSTOMER);
		deactivate(inactive);

		assertFieldErrors(post(agent, valid()), "customerId");
		assertFieldErrors(post(agent, valid(Map.of("customerId", 999_999_999L))), "customerId");
		assertFieldErrors(post(agent, valid(Map.of("customerId", inactive.getId()))), "customerId");
		assertFieldErrors(post(agent, valid(Map.of("customerId", testUsers.create(Role.AGENT).getId()))),
				"customerId");
	}

	@Test
	void unknownAndInactiveCategoriesAreValidationErrors() {
		String token = testUsers.bearer(Role.CUSTOMER);
		long inactive = newCategory();
		jdbc.update("update categories set active = false where id = ?", inactive);

		assertFieldErrors(post(token, valid(Map.of("categoryId", 999_999_999L))), "categoryId");
		assertFieldErrors(post(token, valid(Map.of("categoryId", inactive))), "categoryId");
	}

	@Test
	void missingAndBlankTextsAreValidationErrors() {
		String token = testUsers.bearer(Role.CUSTOMER);

		assertFieldErrors(post(token, Map.of()), "title", "description");
		assertFieldErrors(post(token, Map.of("title", "          ", "description", " \n          ")), "title",
				"description");
	}

	@Test
	void textsOutsideTheirLengthLimitsAreValidationErrors() {
		String token = testUsers.bearer(Role.CUSTOMER);

		assertFieldErrors(post(token, Map.of("title", "tttt", "description", "ddddddddd")), "title", "description");
		assertFieldErrors(post(token, Map.of("title", "t".repeat(151), "description", "d".repeat(5001))), "title",
				"description");
	}

	@Test
	void lengthsCountCharactersTheWayTheDatabaseDoes() {
		String token = testUsers.bearer(Role.CUSTOMER);
		// One emoji is one character for PostgreSQL but two for String.length().
		String emoji = "😀";

		assertFieldErrors(post(token, Map.of("title", emoji.repeat(4), "description", emoji.repeat(9))), "title",
				"description");
		assertThat(post(token, Map.of("title", emoji.repeat(150), "description", emoji.repeat(5000))))
			.hasStatus(HttpStatus.CREATED);
	}

	@Test
	void textsThatCannotBeStoredAreValidationErrors() {
		String token = testUsers.bearer(Role.CUSTOMER);
		// PostgreSQL has no U+0000 in text, and half an emoji would be stored as a question mark.
		for (String escape : List.of("\\u0000", "\\ud83d")) {
			String body = "{\"title\": \"Wi-Fi ? down\", \"description\": \"No network ? since morning.\"}";

			assertFieldErrors(post(token, body.replace("?", escape)), "title", "description");
		}
	}

	@ParameterizedTest
	@ValueSource(strings = { "3", "\"3\"" })
	void aPriorityIsANameNeverANumber(String priority) {
		long customerId = testUsers.create(Role.CUSTOMER).getId();
		String body = "{\"title\": \"Wi-Fi is down\", \"description\": \"No network since morning.\", "
				+ "\"customerId\": " + customerId + ", \"priority\": " + priority + "}";

		// Read as a position, 3 would be URGENT.
		assertFieldErrors(post(testUsers.bearer(Role.AGENT), body), "priority");
	}

	@Test
	void everyEndpointNeedsAToken() {
		for (var request : List.of(mvc.get().uri(URL), mvc.get().uri(URL + "/1001"), mvc.post().uri(URL))) {
			assertProblem(request.exchange(), HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
		}
	}

	// --- read ---

	@Test
	void anotherCustomersTicketLooksLikeAMissingOne() {
		long id = createFor(testUsers.create(Role.CUSTOMER));
		String other = testUsers.bearer(Role.CUSTOMER);

		var foreign = get(other, URL + "/" + id);
		var missing = get(other, URL + "/999999999");

		assertProblem(foreign, HttpStatus.NOT_FOUND, "NOT_FOUND");
		assertProblem(missing, HttpStatus.NOT_FOUND, "NOT_FOUND");
		// Apart from the URL that was asked for, nothing may tell the two apart.
		assertThat(body(foreign).get("detail")).isEqualTo(body(missing).get("detail"));
		assertThat(body(foreign).propertyNames()).isEqualTo(body(missing).propertyNames());
	}

	@Test
	void customersListOnlyTheirOwnTicketsNewestFirst() {
		User customer = testUsers.create(Role.CUSTOMER);
		long first = createFor(customer);
		createFor(testUsers.create(Role.CUSTOMER));
		long second = createFor(customer);

		var result = get(testUsers.bearer(customer), URL);

		assertThat(result).hasStatusOk();
		assertThat(ids(result)).containsExactly(second, first);
		assertThat(body(result).get("totalElements").asLong()).isEqualTo(2);
	}

	@Test
	void agentsAndAdminsSeeEveryTicket() {
		long one = createFor(testUsers.create(Role.CUSTOMER));
		long two = createFor(testUsers.create(Role.CUSTOMER));

		for (Role role : List.of(Role.AGENT, Role.ADMIN)) {
			String token = testUsers.bearer(role);

			assertThat(ids(get(token, URL))).startsWith(two, one);
			assertThat(get(token, URL + "/" + one)).hasStatusOk();
		}
	}

	@Test
	void ticketsOfADeactivatedCustomerStayReadableForAgents() {
		User customer = testUsers.create(Role.CUSTOMER);
		long id = createFor(customer);
		deactivate(customer);
		String agent = testUsers.bearer(Role.AGENT);

		assertThat(get(agent, URL + "/" + id)).hasStatusOk();
		assertThat(ids(get(agent, URL))).contains(id);
	}

	@Test
	void aDeactivatedCustomersOldTokenNoLongerWorks() {
		User customer = testUsers.create(Role.CUSTOMER);
		String token = testUsers.bearer(customer);
		deactivate(customer);

		assertProblem(post(token, valid()), HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
		assertProblem(get(token, URL), HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
	}

	@Test
	void aDemotedAgentsOldTokenNoLongerShowsOtherPeoplesTickets() {
		long id = createFor(testUsers.create(Role.CUSTOMER));
		User formerAgent = testUsers.create(Role.AGENT);
		String token = testUsers.bearer(formerAgent);
		jdbc.update("update users set role = 'CUSTOMER' where id = ?", formerAgent.getId());

		assertProblem(get(token, URL + "/" + id), HttpStatus.NOT_FOUND, "NOT_FOUND");
		assertThat(ids(get(token, URL))).isEmpty();
	}

	@Test
	void anAssignedTicketShowsTheAgentWithoutTheirEmail() {
		User customer = testUsers.create(Role.CUSTOMER);
		User agent = testUsers.create(Role.AGENT);
		long id = createFor(customer);
		jdbc.update("update tickets set assignee_id = ? where id = ?", agent.getId(), id);

		JsonNode assignee = body(get(testUsers.bearer(customer), URL + "/" + id)).get("assignee");

		assertThat(assignee.get("id").asLong()).isEqualTo(agent.getId());
		assertThat(assignee.propertyNames()).containsExactlyInAnyOrder("id", "fullName");
	}

	// --- paging and sorting ---

	@Test
	void theListIsPaged() {
		User customer = testUsers.create(Role.CUSTOMER);
		long first = createFor(customer);
		createFor(customer);
		createFor(customer);

		JsonNode page = body(get(testUsers.bearer(customer), URL + "?page=1&size=2"));

		assertThat(page.get("content").size()).isEqualTo(1);
		assertThat(page.get("content").get(0).get("id").asLong()).isEqualTo(first);
		assertThat(page.get("page").asInt()).isEqualTo(1);
		assertThat(page.get("size").asInt()).isEqualTo(2);
		assertThat(page.get("totalElements").asLong()).isEqualTo(3);
		assertThat(page.get("totalPages").asInt()).isEqualTo(2);
	}

	@ParameterizedTest
	@ValueSource(strings = { "createdAt", "updatedAt", "priority", "status", "number", "firstResponseDueAt",
			"resolutionDueAt" })
	void theListCanBeSortedByEachAllowedField(String field) {
		User customer = testUsers.create(Role.CUSTOMER);
		long first = createFor(customer);
		long second = createFor(customer);
		String token = testUsers.bearer(customer);

		// Priority and status are equal here, so for those two the id decides.
		assertThat(ids(get(token, URL + "?sort=" + field + ",asc"))).containsExactly(first, second);
		assertThat(ids(get(token, URL + "?sort=" + field + ",desc"))).containsExactly(second, first);
	}

	@Test
	void sortingByPriorityPutsUrgentTicketsFirst() {
		User customer = testUsers.create(Role.CUSTOMER);
		String agent = testUsers.bearer(Role.AGENT);
		for (String priority : List.of("HIGH", "LOW", "URGENT", "MEDIUM")) {
			post(agent, valid(Map.of("customerId", customer.getId(), "priority", priority)));
		}

		List<String> priorities = new ArrayList<>();
		body(get(testUsers.bearer(customer), URL + "?sort=priority,desc")).get("content")
			.forEach(ticket -> priorities.add(ticket.get("priority").asString()));

		assertThat(priorities).containsExactly("URGENT", "HIGH", "MEDIUM", "LOW");
	}

	@Test
	void creationAndUpdateTimeAreDifferentSortFields() {
		User customer = testUsers.create(Role.CUSTOMER);
		long first = createFor(customer);
		long second = createFor(customer);
		jdbc.update("update tickets set updated_at = updated_at + interval '1 hour' where id = ?", first);
		String token = testUsers.bearer(customer);

		assertThat(ids(get(token, URL))).containsExactly(second, first);
		assertThat(ids(get(token, URL + "?sort=updatedAt,desc"))).containsExactly(first, second);
	}

	@Test
	void sortingByDeadlinePutsTheTicketThatIsDueFirstOnTop() {
		User customer = testUsers.create(Role.CUSTOMER);
		long first = createFor(customer);
		long second = createFor(customer);
		jdbc.update("update tickets set resolution_due_at = resolution_due_at - interval '1 hour' where id = ?", second);
		String token = testUsers.bearer(customer);

		assertThat(ids(get(token, URL + "?sort=resolutionDueAt,asc"))).containsExactly(second, first);
		assertThat(ids(get(token, URL + "?sort=firstResponseDueAt,asc"))).containsExactly(first, second);
	}

	@ParameterizedTest
	@ValueSource(strings = { "title", "customer.passwordHash", "priorityRank", "id" })
	void otherSortFieldsAreValidationErrors(String field) {
		assertFieldErrors(get(testUsers.bearer(Role.AGENT), URL + "?sort=" + field), "sort");
	}

	/**
	 * Ten tickets with ten different customers, assignees, categories and comments must cost as many SQL
	 * statements as two. If the list loaded those one by one, the larger page would need 32 more.
	 */
	@Test
	void listingMoreTicketsDoesNotRunMoreQueries() {
		for (int i = 0; i < 11; i++) {
			assignAndCategorize(createFor(testUsers.create(Role.CUSTOMER)));
		}

		assertSameStatementsForTwoAndTenTickets(testUsers.bearer(Role.AGENT));
	}

	/** The same for a customer, whose list has one more condition. */
	@Test
	void listingMoreOfACustomersTicketsDoesNotRunMoreQueries() {
		User customer = testUsers.create(Role.CUSTOMER);
		for (int i = 0; i < 11; i++) {
			assignAndCategorize(createFor(customer));
		}

		assertSameStatementsForTwoAndTenTickets(testUsers.bearer(customer));
	}

	private void assertSameStatementsForTwoAndTenTickets(String token) {
		// The caller, the page, the total and the comment counts of the page.
		assertThat(statementsFor(token, URL + "?size=2", 2)).isEqualTo(4);
		assertThat(statementsFor(token, URL + "?size=10", 10)).isEqualTo(4);
	}

	private void assignAndCategorize(long ticketId) {
		jdbc.update("insert into ticket_comments (ticket_id, author_id, author_role, body, created_at) "
				+ "select id, customer_id, 'CUSTOMER', 'Any news?', now() from tickets where id = ?", ticketId);
		jdbc.update("update tickets set assignee_id = ?, category_id = ? where id = ?",
				testUsers.create(Role.AGENT).getId(), newCategory(), ticketId);
	}

	/** How many SQL statements Hibernate prepares for one list request. */
	private long statementsFor(String token, String uri, int expectedTickets) {
		Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
		statistics.setStatisticsEnabled(true);
		try {
			statistics.clear();
			var result = get(token, uri);
			long statements = statistics.getPrepareStatementCount();
			assertThat(ids(result)).hasSize(expectedTickets);
			return statements;
		}
		finally {
			statistics.setStatisticsEnabled(false);
		}
	}

	private void assertDueTimesMatchPolicy(JsonNode ticket, String priority) {
		Map<String, Object> policy = jdbc.queryForMap("select * from sla_policies where priority = ?", priority);
		Instant createdAt = Instant.parse(ticket.get("createdAt").asString());
		assertThat(Instant.parse(ticket.get("firstResponseDueAt").asString()))
			.isEqualTo(createdAt.plus(Duration.ofMinutes((Integer) policy.get("first_response_minutes"))));
		assertThat(Instant.parse(ticket.get("resolutionDueAt").asString()))
			.isEqualTo(createdAt.plus(Duration.ofMinutes((Integer) policy.get("resolution_minutes"))));
	}

	private long createFor(User customer) {
		var result = post(testUsers.bearer(customer), valid());
		assertThat(result).hasStatus(HttpStatus.CREATED);
		return body(result).get("id").asLong();
	}

	private void deactivate(User user) {
		jdbc.update("update users set active = false where id = ?", user.getId());
	}

	private long newCategory() {
		return jdbc.queryForObject("insert into categories (name, created_at, updated_at) values (?, now(), now()) "
				+ "returning id", Long.class, "Ticket test " + UUID.randomUUID());
	}

	private static Map<String, Object> valid() {
		return valid(Map.of());
	}

	private static Map<String, Object> valid(Map<String, Object> extra) {
		Map<String, Object> body = new HashMap<>(Map.of("title", TITLE, "description", DESCRIPTION));
		body.putAll(extra);
		return body;
	}

	private MvcTestResult get(String token, String uri) {
		return mvc.get().uri(uri).header(HttpHeaders.AUTHORIZATION, token).exchange();
	}

	private MvcTestResult post(String token, Map<String, Object> body) {
		return post(token, json.writeValueAsString(body));
	}

	private MvcTestResult post(String token, String body) {
		return mvc.post()
			.uri(URL)
			.header(HttpHeaders.AUTHORIZATION, token)
			.contentType(MediaType.APPLICATION_JSON)
			.content(body)
			.exchange();
	}

	private JsonNode body(MvcTestResult result) {
		return json.readTree(result.getResponse().getContentAsByteArray());
	}

	private List<Long> ids(MvcTestResult result) {
		assertThat(result).hasStatusOk();
		List<Long> ids = new ArrayList<>();
		body(result).get("content").forEach(ticket -> ids.add(ticket.get("id").asLong()));
		return ids;
	}

	private void assertFieldErrors(MvcTestResult result, String... fields) {
		assertProblem(result, HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
		List<String> found = new ArrayList<>();
		body(result).get("errors").forEach(error -> found.add(error.get("field").asString()));
		assertThat(found).containsExactlyInAnyOrder(fields);
	}

	private static void assertProblem(MvcTestResult result, HttpStatus status, String code) {
		assertThat(result).hasStatus(status).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(result).bodyJson().extractingPath("$.code").isEqualTo(code);
	}

}
