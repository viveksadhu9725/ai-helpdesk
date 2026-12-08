package io.github.viveksadhu9725.helpdesk.ticket;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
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
 * Changing tickets through the real security filter chain and a real database: status, assignment,
 * edits and escalation. {@link TicketStateMachineTest} covers every pair of statuses.
 */
@IntegrationTest
class TicketWorkflowApiTest {

	private static final String URL = "/api/v1/tickets/";

	private static final String REASON = "The exam is tomorrow and I still can't log in.";

	@Autowired
	private MockMvcTester mvc;

	@Autowired
	private TestUsers testUsers;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JsonMapper json;

	private User customer;

	private User agent;

	private String owner;

	private String agentToken;

	private String admin;

	@BeforeEach
	void people() {
		customer = testUsers.create(Role.CUSTOMER);
		agent = testUsers.create(Role.AGENT);
		owner = testUsers.bearer(customer);
		agentToken = testUsers.bearer(agent);
		admin = testUsers.bearer(Role.ADMIN);
	}

	@AfterEach
	void restoreDefaultSettings() {
		jdbc.update("delete from app_settings");
	}

	// --- status ---

	@Test
	void aTicketGoesThroughItsWholeLife() {
		long id = ticket(Map.of());

		JsonNode started = ok(status(agentToken, id, "IN_PROGRESS"));
		assertThat(started.get("status").asString()).isEqualTo("IN_PROGRESS");
		assertThat(started.get("assignee").get("id").asLong()).isEqualTo(agent.getId());
		assertThat(started.get("firstRespondedAt").isNull()).isFalse();
		assertThat(started.get("version").asLong()).isEqualTo(1);

		assertThat(ok(status(agentToken, id, "WAITING_ON_CUSTOMER")).get("resolvedAt").isNull()).isTrue();
		ok(status(agentToken, id, "IN_PROGRESS"));
		assertThat(ok(status(agentToken, id, "RESOLVED")).get("resolvedAt").isNull()).isFalse();

		JsonNode reopened = ok(status(owner, id, "IN_PROGRESS"));
		assertThat(reopened.get("resolvedAt").isNull()).isTrue();
		assertThat(reopened.get("assignee").get("id").asLong()).isEqualTo(agent.getId());

		ok(status(agentToken, id, "RESOLVED"));
		JsonNode closed = ok(status(owner, id, "CLOSED"));
		assertThat(closed.get("closedAt").isNull()).isFalse();
		assertThat(closed.get("resolvedAt").isNull()).isFalse();
		assertThat(closed.get("firstRespondedAt")).isEqualTo(started.get("firstRespondedAt"));
		assertThat(ok(send(HttpMethod.GET, owner, URL + id, null))).isEqualTo(closed);
	}

	@Test
	void aRefusedMoveIsA409ThatSaysWhatIsAllowedAndChangesNothing() {
		long id = ticket(Map.of());
		JsonNode before = read(id);

		var result = status(agentToken, id, "CLOSED");

		assertProblem(result, HttpStatus.CONFLICT, "INVALID_STATUS_TRANSITION");
		assertThat(body(result).get("detail").asString())
			.isEqualTo("You can't move a ticket from OPEN to CLOSED. From OPEN you can move it to: IN_PROGRESS.");
		assertThat(read(id)).isEqualTo(before);
	}

	@Test
	void aCustomerReopensOnlyWithinTheWindowFromTheSettings() {
		Map<String, Object> eightDaysAgo = Map.of("created_at", ago(Duration.ofDays(9)), "status", "RESOLVED",
				"resolved_at", ago(Duration.ofDays(8)));
		long id = ticket(eightDaysAgo);

		var tooLate = status(owner, id, "IN_PROGRESS");
		assertProblem(tooLate, HttpStatus.CONFLICT, "INVALID_STATUS_TRANSITION");
		assertThat(body(tooLate).get("detail").asString()).contains("7 days").contains("new ticket");

		jdbc.update("insert into app_settings (key, value, updated_at) values ('ticket.reopen_window_days', '9', now())");
		ok(status(owner, id, "IN_PROGRESS"));
	}

	@Test
	void theReopenWindowDoesNotBindStaff() {
		for (String staff : List.of(agentToken, admin)) {
			long id = ticket(Map.of("created_at", ago(Duration.ofDays(101)), "status", "RESOLVED",
					"resolved_at", ago(Duration.ofDays(100))));

			ok(status(staff, id, "IN_PROGRESS"));
		}
	}

	@Test
	void theStatusIsRequiredAndMustExist() {
		long id = ticket(Map.of());

		assertFieldErrors(send(HttpMethod.POST, agentToken, URL + id + "/status", Map.of()), "status");
		assertFieldErrors(status(agentToken, id, "DONE"), "status");
	}

	// --- assign ---

	@Test
	void anAgentTakesATicketAndGivesItBack() {
		long id = ticket(Map.of());

		JsonNode taken = ok(assign(agentToken, id, agent.getId()));
		assertThat(taken.get("assignee").get("id").asLong()).isEqualTo(agent.getId());
		assertThat(taken.get("status").asString()).isEqualTo("OPEN");
		assertThat(taken.get("firstRespondedAt").isNull()).isTrue();

		assertThat(ok(assign(agentToken, id, null)).get("assignee").isNull()).isTrue();
	}

	@Test
	void anAgentCannotAssignOrUnassignAnyoneElse() {
		User colleague = testUsers.create(Role.AGENT);
		long free = ticket(Map.of());
		long taken = ticket(Map.of("assignee_id", colleague.getId()));

		assertProblem(assign(agentToken, free, colleague.getId()), HttpStatus.FORBIDDEN, "FORBIDDEN");
		assertProblem(assign(agentToken, free, 999_999_999L), HttpStatus.FORBIDDEN, "FORBIDDEN");
		assertProblem(assign(agentToken, taken, null), HttpStatus.FORBIDDEN, "FORBIDDEN");
		assertThat(read(free).get("assignee").isNull()).isTrue();
		assertThat(read(taken).get("assignee").get("id").asLong()).isEqualTo(colleague.getId());
	}

	@Test
	void anAgentCannotTakeATicketFromAColleagueButAnAdminCanHandItOver() {
		User colleague = testUsers.create(Role.AGENT);
		long id = ticket(Map.of("assignee_id", colleague.getId()));

		assertProblem(assign(agentToken, id, agent.getId()), HttpStatus.CONFLICT, "CONFLICT");
		assertThat(read(id).get("assignee").get("id").asLong()).isEqualTo(colleague.getId());

		assertThat(ok(assign(admin, id, agent.getId())).get("assignee").get("id").asLong()).isEqualTo(agent.getId());
		assertThat(ok(assign(admin, id, null)).get("assignee").isNull()).isTrue();
	}

	@ParameterizedTest
	@EnumSource(value = TicketStatus.class, names = "CLOSED", mode = EnumSource.Mode.EXCLUDE)
	void aTicketCanBeHandedOverUntilItIsClosedAndKeepsItsStatus(TicketStatus status) {
		long id = ticket(Map.of("status", status.name(), "assignee_id", testUsers.create(Role.AGENT).getId()));

		JsonNode handedOver = ok(assign(admin, id, agent.getId()));

		assertThat(handedOver.get("assignee").get("id").asLong()).isEqualTo(agent.getId());
		assertThat(handedOver.get("status").asString()).isEqualTo(status.name());
	}

	@Test
	void anAdminAssignsAdminsTooButOnlyActiveStaff() {
		long id = ticket(Map.of());
		User otherAdmin = testUsers.create(Role.ADMIN);
		User inactive = testUsers.create(Role.AGENT);
		jdbc.update("update users set active = false where id = ?", inactive.getId());

		assertFieldErrors(assign(admin, id, inactive.getId()), "assigneeId");
		assertFieldErrors(assign(admin, id, customer.getId()), "assigneeId");
		assertFieldErrors(assign(admin, id, 999_999_999L), "assigneeId");
		assertThat(ok(assign(admin, id, otherAdmin.getId())).get("assignee").get("id").asLong())
			.isEqualTo(otherAdmin.getId());
	}

	@Test
	void assigningTheCurrentAssigneeAgainChangesNothing() {
		long id = ticket(Map.of("assignee_id", agent.getId()));
		JsonNode before = read(id);

		assertThat(ok(assign(agentToken, id, agent.getId()))).isEqualTo(before);
		// Also with an old version, so a client can safely repeat a request.
		assertThat(ok(send(HttpMethod.POST, agentToken, URL + id + "/assign",
				Map.of("assigneeId", agent.getId(), "version", 99)))).isEqualTo(before);
		// Also when the assignee has left: the admin's request asks for nothing new.
		jdbc.update("update users set active = false where id = ?", agent.getId());
		assertThat(ok(assign(admin, id, agent.getId()))).isEqualTo(before);
	}

	@Test
	void aClosedTicketCannotBeAssigned() {
		long id = ticket(Map.of("status", "CLOSED", "assignee_id", agent.getId()));

		assertProblem(assign(admin, id, agent.getId()), HttpStatus.CONFLICT, "CONFLICT");
		assertProblem(assign(admin, id, null), HttpStatus.CONFLICT, "CONFLICT");
	}

	@Test
	void anAssignmentBasedOnAnOldVersionIsRefusedWhenTheVersionIsSent() {
		long id = ticket(Map.of());
		ok(assign(agentToken, id, agent.getId()));
		User colleague = testUsers.create(Role.AGENT);

		assertProblem(send(HttpMethod.POST, admin, URL + id + "/assign",
				Map.of("assigneeId", colleague.getId(), "version", 0)), HttpStatus.CONFLICT, "CONFLICT");
		ok(send(HttpMethod.POST, admin, URL + id + "/assign", Map.of("assigneeId", colleague.getId(), "version", 1)));
	}

	@Test
	void leavingOutTheAssigneeIsAnErrorAndDoesNotUnassign() {
		long id = ticket(Map.of("assignee_id", agent.getId()));

		assertFieldErrors(send(HttpMethod.POST, admin, URL + id + "/assign", Map.of()), "assigneeId");
		assertThat(read(id).get("assignee").get("id").asLong()).isEqualTo(agent.getId());
	}

	/** Text is not read as a number or as null: an empty form field must not unassign anyone. */
	@ParameterizedTest
	@ValueSource(strings = { "", "  ", "null", "3" })
	void textInsteadOfAnAssigneeOrVersionIsAnErrorAndChangesNothing(String text) {
		long id = ticket(Map.of("assignee_id", agent.getId()));
		long colleague = testUsers.create(Role.AGENT).getId();

		assertFieldErrors(send(HttpMethod.POST, admin, URL + id + "/assign", Map.of("assigneeId", text)),
				"assigneeId");
		assertFieldErrors(
				send(HttpMethod.POST, admin, URL + id + "/assign", Map.of("assigneeId", colleague, "version", text)),
				"version");
		assertFieldErrors(patch(admin, id, Map.of("categoryId", text, "version", 0)), "categoryId");
		assertThat(read(id).get("assignee").get("id").asLong()).isEqualTo(agent.getId());
	}

	@Test
	void customersCannotAssign() {
		assertProblem(assign(owner, ticket(Map.of()), customer.getId()), HttpStatus.FORBIDDEN, "FORBIDDEN");
	}

	// --- patch ---

	@Test
	void theOwnerEditsTheTextsWhileTheTicketIsOpen() {
		long id = ticket(Map.of());

		JsonNode edited = ok(patch(owner, id, Map.of("title", "  Wi-Fi is slow ", "version", 0)));

		assertThat(edited.get("title").asString()).isEqualTo("Wi-Fi is slow");
		assertThat(edited.get("description").asString()).isEqualTo("No network in the hostel since morning.");
		assertThat(edited.get("version").asLong()).isEqualTo(1);
		assertThat(ok(patch(owner, id, Map.of("description", "Pages take a minute to load.", "version", 1)))
			.get("description")
			.asString()).isEqualTo("Pages take a minute to load.");
	}

	@ParameterizedTest
	@EnumSource(value = TicketStatus.class, names = "OPEN", mode = EnumSource.Mode.EXCLUDE)
	void theOwnerCannotEditOnceTheWorkHasStarted(TicketStatus status) {
		long id = ticket(Map.of("status", status.name()));

		assertProblem(patch(owner, id, Map.of("title", "Wi-Fi is slow", "version", 0)), HttpStatus.CONFLICT,
				"CONFLICT");
		assertThat(read(id).get("title").asString()).isEqualTo("Wi-Fi is down");
	}

	@Test
	void eachSideMayOnlyChangeItsOwnFields() {
		long id = ticket(Map.of());

		assertFieldErrors(patch(owner, id, Map.of("priority", "URGENT", "categoryId", newCategory(), "version", 0)),
				"priority", "categoryId");
		for (String staff : List.of(agentToken, admin)) {
			assertFieldErrors(patch(staff, id,
					Map.of("title", "Wi-Fi is slow", "description", "Pages take a minute to load.", "version", 0)),
					"title", "description");
		}
		assertThat(read(id).get("version").asLong()).isZero();
	}

	@ParameterizedTest
	@EnumSource(value = TicketStatus.class, names = "CLOSED", mode = EnumSource.Mode.EXCLUDE)
	void staffChangePriorityAndCategoryUntilTheTicketIsClosed(TicketStatus status) {
		long id = ticket(Map.of("status", status.name()));
		long categoryId = newCategory();

		JsonNode changed = ok(patch(agentToken, id, Map.of("priority", "HIGH", "categoryId", categoryId, "version", 0)));

		assertThat(changed.get("priority").asString()).isEqualTo("HIGH");
		assertThat(changed.get("category").get("id").asLong()).isEqualTo(categoryId);
	}

	@ParameterizedTest
	@EnumSource(names = { "OPEN", "IN_PROGRESS", "WAITING_ON_CUSTOMER" })
	void aNewPriorityMeansNewDueTimes(TicketStatus status) {
		long id = ticket(Map.of("status", status.name()));

		assertDueTimesMatchPolicy(ok(patch(agentToken, id, Map.of("priority", "HIGH", "version", 0))), "HIGH");
	}

	@Test
	void aResolvedTicketKeepsItsDueTimes() {
		long id = ticket(Map.of("status", "RESOLVED"));
		JsonNode before = read(id);

		JsonNode changed = ok(patch(agentToken, id, Map.of("priority", "HIGH", "version", 0)));

		assertThat(changed.get("priority").asString()).isEqualTo("HIGH");
		assertThat(changed.get("firstResponseDueAt")).isEqualTo(before.get("firstResponseDueAt"));
		assertThat(changed.get("resolutionDueAt")).isEqualTo(before.get("resolutionDueAt"));
	}

	@Test
	void nobodyEditsAClosedTicket() {
		long id = ticket(Map.of("status", "CLOSED"));

		assertProblem(patch(admin, id, Map.of("priority", "HIGH", "version", 0)), HttpStatus.CONFLICT, "CONFLICT");
	}

	@Test
	void theNewCategoryMustBeActiveButTheCurrentOneMayStay() {
		long inactive = newCategory();
		jdbc.update("update categories set active = false where id = ?", inactive);

		assertFieldErrors(patch(agentToken, ticket(Map.of()), Map.of("categoryId", inactive, "version", 0)),
				"categoryId");
		ok(patch(agentToken, ticket(Map.of("category_id", inactive)),
				Map.of("categoryId", inactive, "priority", "LOW", "version", 0)));
	}

	@Test
	void aStaleVersionIsA409AndChangesNothing() {
		long id = ticket(Map.of());
		ok(patch(agentToken, id, Map.of("priority", "HIGH", "version", 0)));

		var stale = patch(admin, id, Map.of("priority", "LOW", "version", 0));

		assertProblem(stale, HttpStatus.CONFLICT, "CONFLICT");
		assertThat(body(stale).get("detail").asString()).contains("changed").contains("again");
		assertThat(read(id).get("priority").asString()).isEqualTo("HIGH");
	}

	@Test
	void theVersionIsRequiredAndTheTextsFollowTheRulesForNewTickets() {
		long id = ticket(Map.of());

		assertFieldErrors(patch(owner, id, Map.of("title", "Wi-Fi is slow")), "version");
		assertFieldErrors(patch(owner, id, Map.of("title", "   ", "description", "short", "version", 0)), "title",
				"description");
		assertFieldErrors(patch(owner, id, Map.of("title", "Wi-Fi \u0000 down", "version", 0)), "title");
	}

	// --- escalate ---

	@Test
	void theOwnerEscalatesOnce() {
		long id = ticket(Map.of());

		JsonNode escalated = ok(escalate(owner, id, "  " + REASON + " "));

		assertThat(escalated.get("priority").asString()).isEqualTo("HIGH");
		assertThat(escalated.get("escalatedAt").isNull()).isFalse();
		assertThat(escalated.get("escalationReason").asString()).isEqualTo(REASON);
		assertDueTimesMatchPolicy(escalated, "HIGH");

		assertProblem(escalate(owner, id, REASON), HttpStatus.CONFLICT, "CONFLICT");
		assertThat(read(id)).isEqualTo(escalated);
	}

	@ParameterizedTest
	@ValueSource(strings = { "IN_PROGRESS", "WAITING_ON_CUSTOMER" })
	void aTicketCanStillBeEscalatedWhileSomeoneWorksOnIt(String status) {
		JsonNode escalated = ok(escalate(owner, ticket(Map.of("status", status)), REASON));

		assertThat(escalated.get("priority").asString()).isEqualTo("HIGH");
		assertThat(escalated.get("status").asString()).isEqualTo(status);
	}

	@Test
	void anUrgentTicketStaysUrgentWhenEscalated() {
		JsonNode escalated = ok(escalate(owner, ticket(Map.of("priority", "URGENT")), REASON));

		assertThat(escalated.get("priority").asString()).isEqualTo("URGENT");
		assertThat(escalated.get("escalatedAt").isNull()).isFalse();
	}

	@ParameterizedTest
	@ValueSource(strings = { "RESOLVED", "CLOSED" })
	void aFinishedTicketCannotBeEscalated(String status) {
		assertProblem(escalate(owner, ticket(Map.of("status", status)), REASON), HttpStatus.CONFLICT, "CONFLICT");
	}

	@Test
	void theReasonMustHave10To500Characters() {
		long id = ticket(Map.of());

		assertFieldErrors(send(HttpMethod.POST, owner, URL + id + "/escalate", Map.of()), "reason");
		assertFieldErrors(escalate(owner, id, "  too short  "), "reason");
		assertFieldErrors(escalate(owner, id, "x".repeat(501)), "reason");
		assertFieldErrors(escalate(owner, id, "No answer \u0000 yet"), "reason");
		ok(escalate(owner, id, "x".repeat(500)));
	}

	@Test
	void staffCannotEscalate() {
		long id = ticket(Map.of());

		assertProblem(escalate(agentToken, id, REASON), HttpStatus.FORBIDDEN, "FORBIDDEN");
		assertProblem(escalate(admin, id, REASON), HttpStatus.FORBIDDEN, "FORBIDDEN");
	}

	// --- everyone ---

	@Test
	void otherCustomersGetTheSame404AsForAMissingTicket() {
		String stranger = testUsers.bearer(Role.CUSTOMER);

		for (long id : List.of(ticket(Map.of()), 999_999_999L)) {
			for (MvcTestResult result : everyChange(stranger, id)) {
				assertProblem(result, HttpStatus.NOT_FOUND, "NOT_FOUND");
				assertThat(body(result).get("detail").asString()).isEqualTo("Ticket not found");
			}
		}
	}

	@Test
	void withoutATokenEveryChangeIsA401() {
		for (MvcTestResult result : everyChange(null, ticket(Map.of()))) {
			assertProblem(result, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
		}
	}

	@Test
	void theRoleInTheDatabaseCountsNotTheOneInTheToken() {
		long id = ticket(Map.of());
		jdbc.update("update users set role = 'CUSTOMER' where id = ?", agent.getId());
		assertProblem(status(agentToken, id, "IN_PROGRESS"), HttpStatus.NOT_FOUND, "NOT_FOUND");

		jdbc.update("update users set role = 'AGENT', active = false where id = ?", agent.getId());
		for (MvcTestResult result : everyChange(agentToken, id)) {
			assertProblem(result, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
		}
	}

	// --- helpers ---

	private List<MvcTestResult> everyChange(String token, long id) {
		return List.of(status(token, id, "CLOSED"), assign(token, id, null),
				patch(token, id, Map.of("title", "Wi-Fi is slow", "version", 0)), escalate(token, id, REASON));
	}

	private long ticket(Map<String, ?> columns) {
		return new TicketRows(jdbc).insert(customer.getId(), columns);
	}

	private long newCategory() {
		return jdbc.queryForObject("insert into categories (name, description, active, created_at, updated_at) "
				+ "values (?, '', true, now(), now()) returning id", Long.class, "Workflow " + UUID.randomUUID());
	}

	private static Timestamp ago(Duration duration) {
		return Timestamp.from(Instant.now().minus(duration));
	}

	private MvcTestResult status(String token, long id, String status) {
		return send(HttpMethod.POST, token, URL + id + "/status", Map.of("status", status));
	}

	private MvcTestResult assign(String token, long id, Long assigneeId) {
		Map<String, Object> body = new HashMap<>();
		body.put("assigneeId", assigneeId);
		return send(HttpMethod.POST, token, URL + id + "/assign", body);
	}

	private MvcTestResult patch(String token, long id, Map<String, ?> body) {
		return send(HttpMethod.PATCH, token, URL + id, body);
	}

	private MvcTestResult escalate(String token, long id, String reason) {
		return send(HttpMethod.POST, token, URL + id + "/escalate", Map.of("reason", reason));
	}

	private JsonNode read(long id) {
		return ok(send(HttpMethod.GET, admin, URL + id, null));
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

	private JsonNode ok(MvcTestResult result) {
		assertThat(result).hasStatusOk();
		return body(result);
	}

	private JsonNode body(MvcTestResult result) {
		return json.readTree(result.getResponse().getContentAsByteArray());
	}

	private void assertFieldErrors(MvcTestResult result, String... fields) {
		assertProblem(result, HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
		assertThat(body(result).get("errors").valueStream().map(error -> error.get("field").asString()))
			.containsExactlyInAnyOrder(fields);
	}

	private static void assertProblem(MvcTestResult result, HttpStatus status, String code) {
		assertThat(result).hasStatus(status).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(result).bodyJson().extractingPath("$.code").isEqualTo(code);
	}

	private void assertDueTimesMatchPolicy(JsonNode ticket, String priority) {
		Map<String, Object> policy = jdbc.queryForMap("select * from sla_policies where priority = ?", priority);
		Instant createdAt = Instant.parse(ticket.get("createdAt").asString());
		assertThat(Instant.parse(ticket.get("firstResponseDueAt").asString()))
			.isEqualTo(createdAt.plus(Duration.ofMinutes((Integer) policy.get("first_response_minutes"))));
		assertThat(Instant.parse(ticket.get("resolutionDueAt").asString()))
			.isEqualTo(createdAt.plus(Duration.ofMinutes((Integer) policy.get("resolution_minutes"))));
	}

}
