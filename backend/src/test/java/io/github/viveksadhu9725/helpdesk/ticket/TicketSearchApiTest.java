package io.github.viveksadhu9725.helpdesk.ticket;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import io.github.viveksadhu9725.helpdesk.IntegrationTest;
import io.github.viveksadhu9725.helpdesk.TestUsers;
import io.github.viveksadhu9725.helpdesk.user.Role;
import io.github.viveksadhu9725.helpdesk.user.User;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Filters and text search of the ticket list, through the whole application. Tests share the
 * database, so each one has its own customer, and the agent's requests filter by that customer.
 */
@IntegrationTest
class TicketSearchApiTest {

	private static final String URL = "/api/v1/tickets";

	private static final String INSTANT_MESSAGE = "Must be a date and time with a time zone, "
			+ "for example 2026-12-01T00:00:00Z.";

	@Autowired
	private MockMvcTester mvc;

	@Autowired
	private TestUsers testUsers;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JsonMapper json;

	private User customer;

	private String customerToken;

	private String agentToken;

	@BeforeEach
	void aCustomerAndAnAgent() {
		customer = testUsers.create(Role.CUSTOMER);
		customerToken = testUsers.bearer(customer);
		agentToken = testUsers.bearer(Role.AGENT);
	}

	// --- each filter alone ---

	@Test
	void severalStatusesMeanAnyOfThem() {
		long open = ticket(Map.of("status", "OPEN"));
		long resolved = ticket(Map.of("status", "RESOLVED"));
		ticket(Map.of("status", "CLOSED"));

		assertThat(filtered("status=OPEN")).containsExactly(open);
		assertThat(filtered("status=OPEN&status=RESOLVED")).containsExactlyInAnyOrder(open, resolved);
		assertThat(filtered("status=OPEN,RESOLVED")).containsExactlyInAnyOrder(open, resolved);
	}

	@Test
	void severalPrioritiesMeanAnyOfThem() {
		long low = ticket(Map.of("priority", "LOW"));
		long urgent = ticket(Map.of("priority", "URGENT"));
		ticket(Map.of("priority", "MEDIUM"));

		assertThat(filtered("priority=URGENT")).containsExactly(urgent);
		assertThat(filtered("priority=LOW&priority=URGENT")).containsExactlyInAnyOrder(low, urgent);
	}

	@Test
	void categoryFilterAlsoFindsTicketsOfAnInactiveCategory() {
		long category = newCategory();
		long found = ticket(Map.of("category_id", category));
		ticket(Map.of("category_id", newCategory()));
		ticket(Map.of());
		jdbc.update("update categories set active = false where id = ?", category);

		assertThat(filtered("categoryId=" + category)).containsExactly(found);
		assertThat(filtered("categoryId=999999999")).isEmpty();
	}

	@Test
	void assigneeFilterAlsoFindsTicketsOfAFormerAgent() {
		User formerAgent = testUsers.create(Role.AGENT);
		long found = ticket(Map.of("assignee_id", formerAgent.getId()));
		ticket(Map.of("assignee_id", testUsers.create(Role.AGENT).getId()));
		ticket(Map.of());
		jdbc.update("update users set role = 'CUSTOMER', active = false where id = ?", formerAgent.getId());

		assertThat(filtered("assigneeId=" + formerAgent.getId())).containsExactly(found);
		assertThat(filtered("assigneeId=" + customer.getId())).isEmpty();
		assertThat(filtered("assigneeId=999999999")).isEmpty();
	}

	@Test
	void unassignedSplitsTheListInTwo() {
		long unassigned = ticket(Map.of());
		long assigned = ticket(Map.of("assignee_id", testUsers.create(Role.AGENT).getId()));

		assertThat(filtered("unassigned=true")).containsExactly(unassigned);
		assertThat(filtered("unassigned=false")).containsExactly(assigned);
	}

	@Test
	void customerFilterShowsOneCustomersTickets() {
		long found = ticket(Map.of());
		new TicketRows(jdbc).insert(testUsers.create(Role.CUSTOMER).getId(), Map.of());

		assertThat(filtered("")).containsExactly(found);
		assertThat(ids(list(agentToken, "customerId=999999999"))).isEmpty();
	}

	@Test
	void breachedMeansEitherDeadlineWasMissed() {
		long onTime = ticket(Map.of());
		long lateAnswer = ticket(Map.of("first_response_breached", true));
		long lateSolution = ticket(Map.of("resolution_breached", true));

		assertThat(filtered("breached=true")).containsExactlyInAnyOrder(lateAnswer, lateSolution);
		assertThat(filtered("breached=false")).containsExactly(onTime);
	}

	@Test
	void theCreationPeriodIncludesItsStartButNotItsEnd() {
		long november = createdAt("2026-11-30T23:59:59.999999Z");
		long firstMoment = createdAt("2026-12-01T00:00:00Z");
		long lastMoment = createdAt("2026-12-01T23:59:59.999999Z");
		long nextDay = createdAt("2026-12-02T00:00:00Z");

		assertThat(filtered("createdFrom=2026-12-01T00:00:00Z")).containsExactly(nextDay, lastMoment, firstMoment);
		assertThat(filtered("createdTo=2026-12-01T00:00:00Z")).containsExactly(november);
		assertThat(filtered("createdFrom=2026-12-01T00:00:00Z&createdTo=2026-12-02T00:00:00Z"))
			.containsExactly(lastMoment, firstMoment);
		// Midnight in India is 18:30 UTC on the day before.
		assertThat(filtered("createdFrom=2026-12-02T05:30:00%2B05:30")).containsExactly(nextDay);
		assertThat(filtered("createdFrom=2026-12-01T00:00:00Z&createdTo=2026-12-01T00:00:00Z")).isEmpty();
	}

	@Test
	void emptyParametersDoNotFilter() {
		long id = ticket(Map.of());

		assertThat(filtered("status=&priority=&categoryId=&assigneeId=&unassigned=&breached=&q=&createdFrom=&createdTo="))
			.containsExactly(id);
		assertThat(filtered("status=OPEN&status=")).containsExactly(id);
	}

	// --- combinations and paging ---

	@Test
	void differentFiltersMustAllMatch() {
		long agent = testUsers.create(Role.AGENT).getId();
		long category = newCategory();
		Map<String, Object> matching = Map.of("status", "IN_PROGRESS", "priority", "HIGH", "assignee_id", agent,
				"category_id", category, "resolution_breached", true, "title", "Printer is jammed", "created_at",
				OffsetDateTime.parse("2026-12-01T10:00:00Z"));
		long found = ticket(matching);
		Map<String, Object> nearMisses = Map.of("status", "OPEN", "priority", "LOW", "assignee_id",
				testUsers.create(Role.AGENT).getId(), "category_id", newCategory(), "resolution_breached", false,
				"title", "Scanner is jammed", "created_at", OffsetDateTime.parse("2026-12-03T10:00:00Z"));
		// One ticket per filter that differs only in what that filter looks at.
		nearMisses.forEach((column, value) -> ticket(with(matching, column, value)));

		assertThat(filtered("status=IN_PROGRESS&status=RESOLVED&priority=HIGH&assigneeId=" + agent + "&categoryId="
				+ category + "&breached=true&q=printer&createdFrom=2026-12-01T00:00:00Z&createdTo=2026-12-02T00:00:00Z"))
			.containsExactly(found);
	}

	@Test
	void pagingCountsAndSplitsOnlyTheMatchingTickets() {
		List<Long> matching = new ArrayList<>();
		for (int i = 0; i < 5; i++) {
			matching.addFirst(ticket(Map.of("title", "Printer is jammed")));
			ticket(Map.of("title", "Printer is jammed", "status", "CLOSED"));
			ticket(Map.of());
		}
		String filter = "customerId=" + customer.getId() + "&status=OPEN&q=printer&size=2&page=";

		var second = list(agentToken, filter + 1);

		assertThat(ids(list(agentToken, filter + 0))).isEqualTo(matching.subList(0, 2));
		assertThat(ids(second)).isEqualTo(matching.subList(2, 4));
		assertThat(ids(list(agentToken, filter + 2))).isEqualTo(matching.subList(4, 5));
		assertThat(body(second).get("totalElements").asLong()).isEqualTo(5);
		assertThat(body(second).get("totalPages").asInt()).isEqualTo(3);
	}

	// --- customers ---

	@Test
	void aCustomersFiltersOnlySearchTheirOwnTickets() {
		long category = newCategory();
		Map<String, Object> columns = Map.of("title", "Printer is jammed", "priority", "HIGH", "category_id", category);
		long own = ticket(columns);
		ticket(Map.of());
		long foreign = new TicketRows(jdbc).insert(testUsers.create(Role.CUSTOMER).getId(), columns);

		for (String filter : List.of("q=printer", "priority=HIGH", "categoryId=" + category,
				"status=OPEN&priority=HIGH&categoryId=" + category + "&createdFrom=2020-01-01T00:00:00Z&q=printer")) {
			assertThat(ids(list(customerToken, filter))).as(filter).containsExactly(own);
		}
		assertThat(ids(list(customerToken, "q=HD-" + foreign))).isEmpty();
	}

	/** The total comes from a query of its own, which must not count other customers' tickets. */
	@Test
	void aCustomersTotalCountsOnlyTheirOwnTickets() {
		Map<String, Object> printer = Map.of("title", "Printer is jammed");
		ticket(printer);
		ticket(printer);
		new TicketRows(jdbc).insert(testUsers.create(Role.CUSTOMER).getId(), printer);

		// A full first page, because Spring Data only counts when there may be more.
		JsonNode page = body(list(customerToken, "q=printer&size=1"));

		assertThat(page.get("content")).hasSize(1);
		assertThat(page.get("totalElements").asLong()).isEqualTo(2);
	}

	@ParameterizedTest
	@ValueSource(strings = { "assigneeId=1", "unassigned=true", "unassigned=false", "breached=true", "breached=false" })
	void staffFiltersAreValidationErrorsForCustomers(String filter) {
		assertFieldError(list(customerToken, filter), filter.split("=")[0],
				"Only agents and admins can use this filter.");
	}

	@Test
	void aCustomerMayNotEvenFilterByTheirOwnId() {
		assertFieldError(list(customerToken, "customerId=" + customer.getId()), "customerId",
				"Only agents and admins can use this filter.");
	}

	@Test
	void aDemotedAgentsOldTokenNoLongerAllowsStaffFilters() {
		User formerAgent = testUsers.create(Role.AGENT);
		String token = testUsers.bearer(formerAgent);
		jdbc.update("update users set role = 'CUSTOMER' where id = ?", formerAgent.getId());

		assertFieldError(list(token, "unassigned=true"), "unassigned", "Only agents and admins can use this filter.");
	}

	// --- invalid values ---

	@ParameterizedTest
	@ValueSource(strings = { "status=DONE", "status=OPEN&status=DONE", "status=open", "status=0", "status=OPEN,DONE" })
	void unknownStatusesAreValidationErrorsThatListTheAllowedOnes(String filter) {
		assertFieldError(list(agentToken, filter), "status",
				"Must be one of: OPEN, IN_PROGRESS, WAITING_ON_CUSTOMER, RESOLVED, CLOSED.");
	}

	@Test
	void unknownPrioritiesAreValidationErrorsThatListTheAllowedOnes() {
		assertFieldError(list(agentToken, "priority=CRITICAL"), "priority",
				"Must be one of: LOW, MEDIUM, HIGH, URGENT.");
	}

	/** Plain dates have no time zone, and Spring would read a bare number as milliseconds since 1970. */
	@ParameterizedTest
	@ValueSource(strings = { "2026-12-01", "2026", "2026-12-01T00:00:00", "yesterday", "2026-13-01T00:00:00Z",
			"-999999-01-01T00:00:00Z", "%2B999999-01-01T00:00:00Z" })
	void onlyFullTimestampsWithATimeZoneAreAccepted(String value) {
		assertFieldError(list(agentToken, "createdFrom=" + value), "createdFrom", INSTANT_MESSAGE);
		assertFieldError(list(agentToken, "createdTo=" + value), "createdTo", INSTANT_MESSAGE);
	}

	@Test
	void aPeriodThatEndsBeforeItStartsIsAValidationError() {
		assertFieldError(list(agentToken, "createdFrom=2026-12-02T00:00:00Z&createdTo=2026-12-01T00:00:00Z"),
				"createdFrom", "Must not be after createdTo.");
	}

	@Test
	void anAssigneeAndUnassignedContradictEachOther() {
		assertFieldError(list(agentToken, "assigneeId=1&unassigned=true"), "unassigned",
				"Can't be combined with assigneeId.");
		assertThat(list(agentToken, "assigneeId=1&unassigned=false")).hasStatusOk();
	}

	@Test
	void searchTextThatIsTooLongOrCannotBeStoredIsAValidationError() {
		assertThat(list(agentToken, "q=" + "x".repeat(100))).hasStatusOk();
		assertFieldError(list(agentToken, "q=" + "x".repeat(101)), "q",
				"Search text must be at most 100 characters long.");
		assertFieldError(list(agentToken, "q=wi%00fi"), "q", "Search text must not contain invalid characters.");
	}

	@Test
	void searchTextWithMoreThanTenWordsIsAValidationError() {
		assertThat(list(agentToken, "q=a%20b%20c%20d%20e%20f%20g%20h%20i%20j")).hasStatusOk();
		assertFieldError(list(agentToken, "q=a%20b%20c%20d%20e%20f%20g%20h%20i%20j%20k"), "q", "Search for at most 10 words.");
	}

	/** Spring would use only the first number, and join two search texts with a comma. */
	@ParameterizedTest
	@ValueSource(strings = { "categoryId=1&categoryId=2", "categoryId=&categoryId=2", "assigneeId=1&assigneeId=2",
			"unassigned=true&unassigned=false", "customerId=1&customerId=2", "breached=true&breached=false",
			"q=printer&q=jam", "createdFrom=2026-12-01T00:00:00Z&createdFrom=2026-12-02T00:00:00Z",
			"createdTo=2026-12-01T00:00:00Z&createdTo=2026-12-02T00:00:00Z", "page=0&page=1", "size=1&size=2",
			"sort=priority&sort=desc" })
	void parametersWithOneValueMustNotBeRepeated(String query) {
		assertFieldError(list(agentToken, query), query.split("=")[0], "Must be sent only once.");
	}

	// --- text search ---

	@ParameterizedTest
	@ValueSource(strings = { "receipt", "RECEIPT", "ceip", "fee receipt", "receipt  fee", "fee receipt", "hostel", "fee hostel",
			"école", "ÉCOLE", "12,000" })
	void everyWordMustAppearInTheTitleOrTheDescription(String text) {
		long found = ticket(Map.of("title", "Fee receipt is wrong", "description",
				"I paid 12,000 for the hostel of the École."));
		ticket(Map.of("title", "Library card lost", "description", "Please send a new one."));

		assertThat(search(text)).containsExactly(found);
	}

	@Test
	void oneMissingWordMeansNoMatch() {
		ticket(Map.of("title", "Fee receipt is wrong"));

		assertThat(search("receipt projector")).isEmpty();
	}

	@Test
	void blankSearchTextIsIgnored() {
		long id = ticket(Map.of());

		assertThat(search("   ")).containsExactly(id);
	}

	@ParameterizedTest
	@ValueSource(strings = { "HD-77123456", "hd-77123456", "77123456", "HD-771", "771", "771 wi-fi" })
	void aTicketIsFoundByItsNumberOrTheStartOfIt(String text) {
		jdbc.update("delete from tickets where id in (77123456, 88123456)");
		long found = ticket(Map.of("id", 77_123_456L));
		ticket(Map.of("id", 88_123_456L));

		assertThat(search(text)).containsExactly(found);
	}

	@Test
	void theMiddleOfANumberAndTheLettersAloneAreNotANumber() {
		jdbc.update("delete from tickets where id in (77123456, 88123456)");
		ticket(Map.of("id", 77_123_456L));
		long aboutHd = ticket(Map.of("title", "HD projector is blurry"));

		assertThat(search("123456")).isEmpty();
		// "HD" starts every ticket number, so treating it as one would find everything.
		assertThat(search("HD")).containsExactly(aboutHd);
		assertThat(search("HD-")).isEmpty();
	}

	@Test
	void aTicketThatMentionsANumberIsFoundToo() {
		long mentions = ticket(Map.of("description", "Same problem as in HD-99999999, please help."));

		assertThat(search("HD-99999999")).containsExactly(mentions);
	}

	@ParameterizedTest
	@CsvSource(quoteCharacter = '`', textBlock = """
			%,        Battery at 100% but off
			0%,       Battery at 100% but off
			_,        Field user_name is empty
			r_n,      Field user_name is empty
			\\,       Share \\\\files is missing
			\\files,  Share \\\\files is missing
			',        Can't open the door
			&|!():*<->, Error &|!():*<-> appears
			""")
	void specialCharactersAreSearchedLiterally(String text, String title) {
		long found = ticket(Map.of("title", title));
		ticket(Map.of("title", "Field username or 1000"));

		assertThat(search(text)).containsExactly(found);
	}

	private long ticket(Map<String, ?> columns) {
		return new TicketRows(jdbc).insert(customer.getId(), columns);
	}

	private long createdAt(String time) {
		return ticket(Map.of("created_at", OffsetDateTime.parse(time)));
	}

	private static Map<String, Object> with(Map<String, Object> columns, String column, Object value) {
		Map<String, Object> changed = new HashMap<>(columns);
		changed.put(column, value);
		return changed;
	}

	private long newCategory() {
		return jdbc.queryForObject("insert into categories (name, created_at, updated_at) values (?, now(), now()) "
				+ "returning id", Long.class, "Search test " + UUID.randomUUID());
	}

	/** What the agent sees of this test's customer with the given, already encoded, query string. */
	private List<Long> filtered(String query) {
		return ids(list(agentToken, "customerId=" + customer.getId() + "&" + query));
	}

	private List<Long> search(String text) {
		return ids(mvc.get()
			.uri(URL + "?customerId={customer}&q={text}", customer.getId(), text)
			.header(HttpHeaders.AUTHORIZATION, agentToken)
			.exchange());
	}

	private MvcTestResult list(String token, String query) {
		return mvc.get()
			.uri(URI.create(URL + "?" + query))
			.header(HttpHeaders.AUTHORIZATION, token)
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

	private void assertFieldError(MvcTestResult result, String field, String message) {
		assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
		JsonNode problem = body(result);
		assertThat(problem.get("code").asString()).isEqualTo("VALIDATION_FAILED");
		assertThat(problem.get("errors")).hasSize(1);
		assertThat(problem.get("errors").get(0).get("field").asString()).isEqualTo(field);
		assertThat(problem.get("errors").get(0).get("message").asString()).isEqualTo(message);
	}

}
