package io.github.viveksadhu9725.helpdesk.ticket;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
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
import jakarta.persistence.EntityManagerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The conversation on a ticket, through the real security filter chain and a real database. */
@IntegrationTest
class TicketCommentApiTest {

	private static final String URL = "/api/v1/tickets/";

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

	// --- writing ---

	@Test
	void aCustomerWritesOnTheirTicketAndReadsTheCommentAtItsLocation() {
		long id = ticket(Map.of());

		var result = comment(owner, id, Map.of("body", "  It is still broken.\n"));

		assertThat(result).hasStatus(HttpStatus.CREATED);
		JsonNode created = body(result);
		assertThat(created.propertyNames()).containsExactlyInAnyOrder("id", "body", "internal", "source", "author",
				"createdAt");
		assertThat(created.get("author").propertyNames()).containsExactlyInAnyOrder("id", "fullName", "role");
		assertThat(created.get("body").asString()).isEqualTo("It is still broken.");
		assertThat(created.get("internal").asBoolean()).isFalse();
		assertThat(created.get("source").asString()).isEqualTo("HUMAN");
		assertThat(created.get("author").get("id").asLong()).isEqualTo(customer.getId());
		assertThat(created.get("author").get("role").asString()).isEqualTo("CUSTOMER");
		String location = URL + id + "/comments/" + created.get("id").asLong();
		assertThat(result).hasHeader(HttpHeaders.LOCATION, location);
		assertThat(ok(get(owner, location))).isEqualTo(created);
	}

	@Test
	void staffWritePublicAndInternalCommentsOnAnyTicket() {
		for (String staff : List.of(agentToken, admin)) {
			long id = ticket(Map.of());

			assertThat(created(comment(staff, id, Map.of("body", "We are on it."))).get("internal").asBoolean())
				.isFalse();
			assertThat(created(comment(staff, id, Map.of("body", "Router again.", "internal", true))).get("internal")
				.asBoolean()).isTrue();
		}
	}

	@Test
	void aCustomerCannotWriteAnInternalComment() {
		long id = ticket(Map.of());

		assertFieldErrors(comment(owner, id, Map.of("body", "Secret", "internal", true)), "internal");
		assertThat(bodies(agentToken, id)).isEmpty();
		created(comment(owner, id, Map.of("body", "Not secret", "internal", false)));
	}

	@Test
	void theBodyMustHave1To5000StorableCharacters() {
		long id = ticket(Map.of());

		assertFieldErrors(comment(owner, id, Map.of()), "body");
		for (String invalid : List.of("", " \n ", "x".repeat(5001), "a\u0000b")) {
			assertFieldErrors(comment(owner, id, Map.of("body", invalid)), "body");
		}
		created(comment(owner, id, Map.of("body", "x")));
		// An emoji is one character, for the database as well.
		created(comment(owner, id, Map.of("body", "😀".repeat(5000))));
	}

	/** An "empty" rich-text box often sends one non-breaking space. It must not count as an answer. */
	@ParameterizedTest
	@ValueSource(strings = { " ", "​", "﻿", "  ​ " })
	void aTextWithNothingToSeeIsBlank(String invisible) {
		long id = ticket(Map.of());

		assertFieldErrors(comment(agentToken, id, Map.of("body", invisible)), "body");
		assertFieldErrors(status(agentToken, id, Map.of("status", "IN_PROGRESS", "note", invisible)), "note");
		assertThat(read(id).get("firstRespondedAt").isNull()).isTrue();
		created(comment(agentToken, id, Map.of("body", "Line one\n" + invisible + "\nline two")));
	}

	@Test
	void nobodyCommentsOnAClosedTicket() {
		long id = ticket(Map.of("status", "CLOSED"));

		for (String token : List.of(owner, agentToken, admin)) {
			var result = comment(token, id, Map.of("body", "One more thing"));
			assertProblem(result, HttpStatus.CONFLICT, "CONFLICT");
			assertThat(body(result).get("detail").asString()).contains("closed");
		}
		assertProblem(comment(agentToken, id, Map.of("body", "For the team", "internal", true)), HttpStatus.CONFLICT,
				"CONFLICT");
		assertThat(bodies(agentToken, id)).isEmpty();
	}

	// --- side effects ---

	@Test
	void theFirstPublicStaffCommentIsTheFirstResponse() {
		long id = ticket(Map.of());

		created(comment(owner, id, Map.of("body", "Hello?")));
		created(comment(agentToken, id, Map.of("body", "Looks like the router.", "internal", true)));
		assertThat(read(id).get("firstRespondedAt").isNull()).isTrue();

		JsonNode answer = created(comment(agentToken, id, Map.of("body", "We are on it.")));
		assertThat(read(id).get("firstRespondedAt")).isEqualTo(answer.get("createdAt"));

		created(comment(admin, id, Map.of("body", "Almost done.")));
		assertThat(read(id).get("firstRespondedAt")).isEqualTo(answer.get("createdAt"));
	}

	@ParameterizedTest
	@EnumSource(value = TicketStatus.class, names = "CLOSED", mode = EnumSource.Mode.EXCLUDE)
	void onlyTheCustomersReplyWakesOnlyAWaitingTicket(TicketStatus status) {
		long id = ticket(Map.of("status", status.name(), "assignee_id", agent.getId()));

		created(comment(agentToken, id, Map.of("body", "Any news?")));
		created(comment(admin, id, Map.of("body", "Still waiting.", "internal", true)));
		assertThat(read(id).get("status").asString()).isEqualTo(status.name());

		created(comment(owner, id, Map.of("body", "Here is the photo.")));
		JsonNode after = read(id);
		assertThat(after.get("status").asString())
			.isEqualTo(status == TicketStatus.WAITING_ON_CUSTOMER ? "IN_PROGRESS" : status.name());
		assertThat(after.get("assignee").get("id").asLong()).isEqualTo(agent.getId());
	}

	@Test
	void everyCommentMovesTheTicketUpInTheQueue() {
		Timestamp yesterday = Timestamp.from(Instant.now().minus(Duration.ofDays(1)));
		record Case(String token, Map<String, ?> request) {
		}
		for (Case one : List.of(new Case(owner, Map.of("body", "Hello?")),
				new Case(agentToken, Map.of("body", "Public")),
				new Case(agentToken, Map.of("body", "Internal", "internal", true)))) {
			long quiet = ticket(Map.of());
			long busy = ticket(Map.of("created_at", yesterday, "first_responded_at", yesterday));
			jdbc.update("update tickets set updated_at = ? where id in (?, ?)", yesterday, quiet, busy);

			JsonNode comment = created(comment(one.token(), busy, one.request()));

			assertThat(Instant.parse(read(busy).get("updatedAt").asString()))
				.isAfterOrEqualTo(Instant.parse(comment.get("createdAt").asString()));
			assertThat(ok(get(admin, "/api/v1/tickets?sort=updatedAt,desc&customerId=" + customer.getId()))
				.get("content")
				.get(0)
				.get("id")
				.asLong()).isEqualTo(busy);
			jdbc.update("delete from tickets where id in (?, ?)", quiet, busy);
		}
	}

	/** An agent who is just changing the priority should not be stopped by "thank you". */
	@Test
	void aCommentThatChangesNothingElseKeepsTheVersion() {
		long id = ticket(Map.of());
		created(comment(owner, id, Map.of("body", "Thank you!")));

		assertThat(read(id).get("version").asLong()).isZero();
		ok(send(HttpMethod.PATCH, agentToken, URL + id, Map.of("priority", "HIGH", "version", 0)));

		created(comment(agentToken, id, Map.of("body", "We are on it.")));
		assertThat(read(id).get("version").asLong()).as("first response recorded").isEqualTo(2);
	}

	// --- reading ---

	@Test
	void customersNeverSeeInternalComments() {
		long id = ticket(Map.of());
		created(comment(owner, id, Map.of("body", "one")));
		long internal = created(comment(agentToken, id, Map.of("body", "two", "internal", true))).get("id").asLong();
		created(comment(agentToken, id, Map.of("body", "three")));

		assertThat(bodies(owner, id)).containsExactly("one", "three");
		JsonNode page = ok(get(owner, URL + id + "/comments?size=1"));
		assertThat(page.get("totalElements").asLong()).isEqualTo(2);
		assertThat(page.get("totalPages").asInt()).isEqualTo(2);
		assertProblem(get(owner, URL + id + "/comments/" + internal), HttpStatus.NOT_FOUND, "NOT_FOUND");

		for (String staff : List.of(agentToken, admin)) {
			assertThat(bodies(staff, id)).containsExactly("one", "two", "three");
			assertThat(ok(get(staff, URL + id + "/comments/" + internal)).get("internal").asBoolean()).isTrue();
		}
	}

	@Test
	void theCommentCountOfATicketIsWhatTheCallerCanSee() {
		long id = ticket(Map.of());
		long quiet = ticket(Map.of());
		created(comment(owner, id, Map.of("body", "one")));
		created(comment(agentToken, id, Map.of("body", "two", "internal", true)));
		created(comment(agentToken, id, Map.of("body", "three", "internal", true)));

		assertThat(ok(get(owner, URL + id)).get("commentCount").asLong()).isEqualTo(1);
		assertThat(ok(get(agentToken, URL + id)).get("commentCount").asLong()).isEqualTo(3);
		assertThat(countsInList(owner)).isEqualTo(Map.of(id, 1L, quiet, 0L));
		assertThat(countsInList(admin)).isEqualTo(Map.of(id, 3L, quiet, 0L));
		// Every answer with a ticket in it, not only the reads.
		assertThat(ok(send(HttpMethod.POST, owner, URL + id + "/escalate", Map.of("reason", "The exam is tomorrow.")))
			.get("commentCount")
			.asLong()).isEqualTo(1);
		assertThat(ok(send(HttpMethod.POST, agentToken, URL + id + "/assign", Map.of("assigneeId", agent.getId())))
			.get("commentCount")
			.asLong()).isEqualTo(3);
	}

	@Test
	void commentsArePagedOldestFirstUnlessAskedOtherwise() {
		long id = ticket(Map.of());
		for (String text : List.of("one", "two", "three")) {
			created(comment(owner, id, Map.of("body", text)));
		}

		assertThat(bodies(owner, id, "?size=2")).containsExactly("one", "two");
		assertThat(bodies(owner, id, "?size=2&page=1")).containsExactly("three");
		assertThat(bodies(owner, id, "?sort=createdAt,desc")).containsExactly("three", "two", "one");
		assertFieldErrors(get(owner, URL + id + "/comments?sort=body"), "sort");
		assertFieldErrors(get(owner, URL + id + "/comments?page=-1"), "page");
		assertFieldErrors(get(owner, URL + id + "/comments?size=1&size=2"), "size");
	}

	@Test
	void aCommentIsOnlyFoundOnItsOwnTicket() {
		long comment = created(comment(owner, ticket(Map.of()), Map.of("body", "one"))).get("id").asLong();

		assertProblem(get(owner, URL + ticket(Map.of()) + "/comments/" + comment), HttpStatus.NOT_FOUND, "NOT_FOUND");
	}

	@Test
	void aMessageFromTheTeamKeepsItsRoleWhenTheAuthorChangesTheirs() {
		long id = ticket(Map.of());
		created(comment(agentToken, id, Map.of("body", "We are on it.")));
		jdbc.update("update users set role = 'CUSTOMER' where id = ?", agent.getId());

		assertThat(ok(get(owner, URL + id + "/comments")).get("content").get(0).get("author").get("role").asString())
			.isEqualTo("AGENT");
		// The former agent no longer sees any of it, whatever their token says.
		assertProblem(get(agentToken, URL + id + "/comments"), HttpStatus.NOT_FOUND, "NOT_FOUND");
	}

	@Test
	void moreCommentsDoNotRunMoreQueries() {
		long id = ticket(Map.of());
		for (int i = 0; i < 11; i++) {
			created(comment(testUsers.bearer(Role.AGENT), id, Map.of("body", "Comment " + i)));
		}

		long forTwo = statementsFor(URL + id + "/comments?size=2");

		assertThat(statementsFor(URL + id + "/comments?size=10")).isEqualTo(forTwo);
	}

	// --- who ---

	@Test
	void otherCustomersGetTheSame404AsForAMissingTicket() {
		long ticket = ticket(Map.of());
		long comment = created(comment(owner, ticket, Map.of("body", "one"))).get("id").asLong();
		String stranger = testUsers.bearer(Role.CUSTOMER);

		for (long id : List.of(ticket, 999_999_999L)) {
			for (MvcTestResult result : List.of(comment(stranger, id, Map.of("body", "Hi")),
					get(stranger, URL + id + "/comments"), get(stranger, URL + id + "/comments/" + comment))) {
				assertProblem(result, HttpStatus.NOT_FOUND, "NOT_FOUND");
				assertThat(body(result).get("detail").asString()).isEqualTo("Ticket not found");
			}
		}
		assertProblem(get(admin, URL + "999999999/comments"), HttpStatus.NOT_FOUND, "NOT_FOUND");
		assertThat(bodies(owner, ticket)).containsExactly("one");
	}

	@Test
	void withoutATokenOrWithADisabledAccountItIsA401() {
		long id = ticket(Map.of());
		jdbc.update("update users set active = false where id = ?", agent.getId());

		for (String token : new String[] { null, agentToken }) {
			assertProblem(comment(token, id, Map.of("body", "Hi")), HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
			assertProblem(get(token, URL + id + "/comments"), HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
			assertProblem(get(token, URL + id + "/comments/1"), HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
		}
	}

	// --- notes with a status change ---

	@Test
	void aNoteBecomesAPublicCommentOfTheOneWhoChangedTheStatus() {
		long id = ticket(Map.of());

		JsonNode started = ok(status(agentToken, id, Map.of("status", "IN_PROGRESS", "note", "  On it. ")));

		assertThat(started.get("commentCount").asLong()).isEqualTo(1);
		JsonNode note = ok(get(owner, URL + id + "/comments")).get("content").get(0);
		assertThat(note.get("body").asString()).isEqualTo("On it.");
		assertThat(note.get("author").get("id").asLong()).isEqualTo(agent.getId());
		assertThat(note.get("createdAt")).isEqualTo(started.get("firstRespondedAt"));
	}

	@Test
	void staffCanMakeTheNoteInternal() {
		long id = ticket(Map.of());

		JsonNode started = ok(
				status(agentToken, id, Map.of("status", "IN_PROGRESS", "note", "Router again.", "internal", true)));

		assertThat(started.get("firstRespondedAt").isNull()).as("the customer sees the new status").isFalse();
		assertThat(bodies(owner, id)).isEmpty();
		assertThat(bodies(admin, id)).containsExactly("Router again.");
	}

	@Test
	void customersExplainWhyTheyReopenOrClose() {
		Timestamp now = Timestamp.from(Instant.now());
		long id = ticket(Map.of("created_at", now, "status", "RESOLVED", "resolved_at", now));

		assertFieldErrors(status(owner, id, Map.of("status", "CLOSED", "note", "Secret", "internal", true)),
				"internal");
		ok(status(owner, id, Map.of("status", "IN_PROGRESS", "note", "Broken again.", "internal", false)));
		// A form with an unticked box and an empty text field left out.
		ok(status(agentToken, id, Map.of("status", "RESOLVED", "internal", false)));
		JsonNode closed = ok(status(owner, id, Map.of("status", "CLOSED", "note", "Thank you!")));

		assertThat(closed.get("commentCount").asLong()).isEqualTo(2);
		assertThat(bodies(owner, id)).containsExactly("Broken again.", "Thank you!");
	}

	@Test
	void aNoteCanBeAsLongAsAComment() {
		long id = ticket(Map.of());

		ok(status(agentToken, id, Map.of("status", "IN_PROGRESS", "note", "😀".repeat(5000))));

		assertThat(bodies(owner, id)).containsExactly("😀".repeat(5000));
	}

	@Test
	void aRefusedStatusChangeSavesNoNote() {
		long id = ticket(Map.of());

		assertProblem(status(agentToken, id, Map.of("status", "CLOSED", "note", "Done.")), HttpStatus.CONFLICT,
				"INVALID_STATUS_TRANSITION");
		assertThat(bodies(admin, id)).isEmpty();
	}

	@ParameterizedTest
	@ValueSource(strings = { "", "  ", "a\u0000b" })
	void anUnusableNoteIsAnErrorAndChangesNothing(String note) {
		long id = ticket(Map.of());

		assertFieldErrors(status(agentToken, id, Map.of("status", "IN_PROGRESS", "note", note)), "note");
		assertFieldErrors(status(agentToken, id, Map.of("status", "IN_PROGRESS", "note", "x".repeat(5001))), "note");
		assertFieldErrors(status(agentToken, id, Map.of("status", "IN_PROGRESS", "internal", true)), "internal");
		assertThat(read(id).get("status").asString()).isEqualTo("OPEN");
	}

	// --- helpers ---

	private long ticket(Map<String, ?> columns) {
		return new TicketRows(jdbc).insert(customer.getId(), columns);
	}

	private MvcTestResult comment(String token, long id, Map<String, ?> body) {
		return send(HttpMethod.POST, token, URL + id + "/comments", body);
	}

	private MvcTestResult status(String token, long id, Map<String, ?> body) {
		return send(HttpMethod.POST, token, URL + id + "/status", body);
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

	private List<String> bodies(String token, long id) {
		return bodies(token, id, "");
	}

	private List<String> bodies(String token, long id, String query) {
		return ok(get(token, URL + id + "/comments" + query)).get("content")
			.valueStream()
			.map(comment -> comment.get("body").asString())
			.toList();
	}

	/** Comment counts of this test's customer, by ticket id, as the ticket list shows them. */
	private Map<Long, Long> countsInList(String token) {
		String filter = token.equals(owner) ? "" : "?customerId=" + customer.getId();
		Map<Long, Long> counts = new HashMap<>();
		ok(get(token, "/api/v1/tickets" + filter)).get("content")
			.forEach(ticket -> counts.put(ticket.get("id").asLong(), ticket.get("commentCount").asLong()));
		return counts;
	}

	private long statementsFor(String uri) {
		Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
		statistics.setStatisticsEnabled(true);
		try {
			statistics.clear();
			ok(get(owner, uri));
			return statistics.getPrepareStatementCount();
		}
		finally {
			statistics.setStatisticsEnabled(false);
		}
	}

	private JsonNode read(long id) {
		return ok(get(admin, URL + id));
	}

	private JsonNode created(MvcTestResult result) {
		assertThat(result).hasStatus(HttpStatus.CREATED);
		return body(result);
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

}
