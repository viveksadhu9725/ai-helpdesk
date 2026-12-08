package io.github.viveksadhu9725.helpdesk.report;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.annotation.Transactional;

import io.github.viveksadhu9725.helpdesk.IntegrationTest;
import io.github.viveksadhu9725.helpdesk.TestUsers;
import io.github.viveksadhu9725.helpdesk.user.Role;
import io.github.viveksadhu9725.helpdesk.user.User;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The numbers of both reports for 26 tickets. I counted every expected number by hand from the table
 * below; the comments name the tickets behind it.
 *
 * <p>Each test runs in one transaction that is rolled back, so it can empty the tables that all tests
 * share. MockMvc handles requests on the test's own thread, inside that transaction.
 */
@IntegrationTest
@Transactional
class ReportNumbersTest {

	/** Monday to Sunday. */
	private static final String WEEK = "from=2026-11-02T00:00:00Z&to=2026-11-09T00:00:00Z";

	/**
	 * All times are in November 2026, UTC: "2 09:30" is 2 November. Tickets 1 to 5 were created before
	 * the week, 6 to 23 in it and 24 to 26 after it. F and R mark a missed first response and resolution.
	 *
	 * <p>On the boundary: 3 was resolved and 6 created exactly at the start, which belongs to the week.
	 * 9 was closed, 12 resolved, 23 answered and 24 created exactly at the end, which doesn't. 2 and 22
	 * were created one microsecond before the start and the end.
	 *
	 * <p>The customers cancelled 5 and 15. An admin closed 14, which the application also saves as a response.
	 */
	private static final String TICKETS = """
			no | created           | answered | resolved | closed  | status              | priority | category  | assignee | marks
			 1 | 1 08:00           | 1 09:00  | 1 12:00  | 1 13:00 | CLOSED              | LOW      | Billing   | Asha     | -
			 2 | 1 23:59:59.999999 | -        | -        | -       | OPEN                | MEDIUM   | -         | -        | F
			 3 | 1 10:00           | 1 10:30  | 2 00:00  | -       | RESOLVED            | MEDIUM   | Technical | Asha     | -
			 4 | 1 12:00           | 3 12:00  | 4 12:00  | 5 12:00 | CLOSED              | HIGH     | Old       | Eve      | FR
			 5 | 1 09:00           | -        | -        | 3 09:00 | CLOSED              | LOW      | -         | -        | -
			 6 | 2 00:00           | 2 00:10  | 2 01:00  | 3 01:00 | CLOSED              | URGENT   | Billing   | Asha     | -
			 7 | 2 09:00           | 2 09:30  | 2 11:00  | -       | RESOLVED            | HIGH     | Billing   | Asha     | -
			 8 | 2 10:00           | 2 11:00  | 3 10:00  | 6 10:00 | CLOSED              | MEDIUM   | Technical | Ben      | -
			 9 | 3 08:00           | 3 08:20  | 3 12:00  | 9 00:00 | CLOSED              | MEDIUM   | Technical | Ben      | -
			10 | 3 09:00           | 3 12:00  | 5 09:00  | -       | RESOLVED            | HIGH     | Billing   | Asha     | FR
			11 | 3 10:00           | 3 10:05  | 3 10:30  | 4 10:30 | CLOSED              | URGENT   | -         | Cara     | -
			12 | 4 09:00           | 4 09:45  | 9 00:00  | -       | RESOLVED            | LOW      | Technical | Ben      | -
			13 | 4 10:00           | 4 10:40  | 10 10:00 | 11 9:00 | CLOSED              | HIGH     | Old       | Eve      | R
			14 | 4 11:00           | 4 11:30  | -        | 4 11:30 | CLOSED              | LOW      | -         | -        | -
			15 | 4 12:00           | -        | -        | 6 12:00 | CLOSED              | HIGH     | Billing   | -        | F
			16 | 5 08:00           | 5 08:30  | -        | -       | IN_PROGRESS         | MEDIUM   | Technical | Ben      | R
			17 | 5 09:00           | 5 09:10  | -        | -       | IN_PROGRESS         | HIGH     | Technical | Asha     | R
			18 | 5 10:00           | 5 12:00  | -        | -       | WAITING_ON_CUSTOMER | LOW      | Billing   | Asha     | -
			19 | 6 09:00           | -        | -        | -       | OPEN                | MEDIUM   | Billing   | Asha     | -
			20 | 6 10:00           | -        | -        | -       | OPEN                | URGENT   | -         | -        | FR
			21 | 7 10:00           | 7 10:50  | -        | -       | IN_PROGRESS         | MEDIUM   | Old       | Eve      | -
			22 | 8 23:59:59.999999 | -        | -        | -       | OPEN                | LOW      | -         | -        | -
			23 | 7 11:00           | 9 00:00  | -        | -       | IN_PROGRESS         | HIGH     | Billing   | -        | F
			24 | 9 00:00           | 9 00:30  | 9 02:00  | -       | RESOLVED            | MEDIUM   | Billing   | Asha     | -
			25 | 10 09:00          | -        | -        | -       | OPEN                | LOW      | Technical | Ben      | -
			26 | 10 10:00          | -        | -        | -       | OPEN                | LOW      | Technical | Ben      | -
			""";

	/** The customer escalated 2 (exactly at the start), 17 and 24 (exactly at the end). */
	private static final String EVENTS = """
			ticket | at       | type         | actor
			 4     | 1 20:00  | ESCALATED    | system
			 2     | 2 00:00  | ESCALATED    | customer
			10     | 3 11:00  | SLA_BREACHED | system
			10     | 3 11:00  | ESCALATED    | system
			17     | 5 15:00  | ESCALATED    | customer
			20     | 6 10:30  | ESCALATED    | system
			20     | 6 14:00  | ESCALATED    | system
			23     | 8 20:00  | ESCALATED    | system
			24     | 9 00:00  | ESCALATED    | customer
			""";

	@Autowired
	private MockMvcTester mvc;

	@Autowired
	private TestUsers testUsers;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JsonMapper json;

	private final Map<String, Long> people = new HashMap<>();

	private final Map<String, Long> categories = new HashMap<>();

	private String token;

	@BeforeEach
	void twentySixTickets() {
		jdbc.execute("truncate tickets cascade");
		jdbc.update("update users set active = false");
		jdbc.update("update categories set active = false");
		category("Technical", true);
		category("Billing", true);
		category("Wi-Fi", true);
		category("Old", false);
		category("Old and empty", false);
		person("customer", Role.CUSTOMER);
		person("Ben", Role.AGENT);
		person("Asha", Role.AGENT);
		person("Eve", Role.AGENT);
		person("Cara", Role.ADMIN);
		token = testUsers.bearer(person("Dev", Role.AGENT));
		jdbc.update("update users set active = false where id = ?", people.get("Eve"));

		Map<String, Long> tickets = new HashMap<>();
		rows(TICKETS).forEach(row -> tickets.put(row[0], ticket(row)));
		rows(EVENTS).forEach(row -> jdbc.update(
				"insert into ticket_events (ticket_id, created_at, type, actor_id, actor_role) values (?, ?, ?, ?, ?)",
				tickets.get(row[0]), time(row[1]), row[2], people.get(row[3]),
				row[3].equals("system") ? null : "CUSTOMER"));
	}

	// --- summary ---

	@Test
	void theSummaryHasExactlyTheseParts() {
		JsonNode summary = summary(WEEK);

		assertThat(summary.propertyNames()).containsExactlyInAnyOrder("from", "to", "tickets", "byStatus",
				"byPriority", "byCategory", "firstResponseTime", "resolutionTime", "sla", "escalations", "current",
				"agents");
		assertThat(summary.get("from").asString()).isEqualTo("2026-11-02T00:00:00Z");
		assertThat(summary.get("to").asString()).isEqualTo("2026-11-09T00:00:00Z");
	}

	/**
	 * Created: 6 to 23. Resolved: 3, 4, 6, 7, 8, 9, 10, 11. Closed: 4, 5, 6, 8, 11, 14, 15. Cancelled: 5,
	 * 14, 15. Backlog: 2, 12, 13 (both resolved later), 16 to 23.
	 *
	 * <p>It adds up: 4 at the start (2, 3, 4, 5) + 18 created - 8 resolved - 3 cancelled = 11.
	 */
	@Test
	void whatHappenedInThePeriodCountsWhateverTheAgeOfTheTicket() {
		assertThat(summary(WEEK).get("tickets")).isEqualTo(json("""
				{ "created": 18, "resolved": 8, "closed": 7, "cancelled": 3, "backlog": 11 }"""));
	}

	/** OPEN 19, 20, 22; IN_PROGRESS 16, 17, 21, 23; WAITING 18; RESOLVED 7, 10, 12; the other 7 CLOSED. */
	@Test
	void theTicketsCreatedInThePeriodByTheirStatusNow() {
		JsonNode byStatus = summary(WEEK).get("byStatus");

		assertThat(byStatus).isEqualTo(json("""
				{ "OPEN": 3, "IN_PROGRESS": 4, "WAITING_ON_CUSTOMER": 1, "RESOLVED": 3, "CLOSED": 7 }"""));
		assertThat(byStatus.propertyNames()).as("in the order of the workflow")
			.containsExactly("OPEN", "IN_PROGRESS", "WAITING_ON_CUSTOMER", "RESOLVED", "CLOSED");
	}

	/** LOW 12, 14, 18, 22; MEDIUM 8, 9, 16, 19, 21; HIGH 7, 10, 13, 15, 17, 23; URGENT 6, 11, 20. */
	@Test
	void theTicketsCreatedInThePeriodByTheirPriorityNow() {
		JsonNode byPriority = summary(WEEK).get("byPriority");

		assertThat(byPriority).isEqualTo(json("""
				{ "LOW": 4, "MEDIUM": 5, "HIGH": 6, "URGENT": 3 }"""));
		assertThat(byPriority.propertyNames()).containsExactly("LOW", "MEDIUM", "HIGH", "URGENT");
	}

	/**
	 * Billing 6, 7, 10, 15, 18, 19, 23; Technical 8, 9, 12, 16, 17; Old 13, 21; none 11, 14, 20, 22. Active
	 * categories are always there, inactive ones only with tickets. "Uncategorised" is last, not sorted by name.
	 */
	@Test
	void theTicketsCreatedInThePeriodByCategory() {
		assertThat(summary(WEEK).get("byCategory")).isEqualTo(json("""
				[ { "categoryId": %d, "name": "Billing", "count": 7 },
				  { "categoryId": %d, "name": "Old", "count": 2 },
				  { "categoryId": %d, "name": "Technical", "count": 5 },
				  { "categoryId": %d, "name": "Wi-Fi", "count": 0 },
				  { "categoryId": null, "name": "Uncategorised", "count": 4 } ]""".formatted(categories.get("Billing"),
				categories.get("Old"), categories.get("Technical"), categories.get("Wi-Fi"))));
	}

	/**
	 * In minutes: 5 (11), 10 (6), 10 (17), 20 (9), 30 (7), 30 (16), <b>40</b> (13), 45 (12), 50 (21), 60 (8),
	 * 120 (18), 180 (10), 2880 (4). Together 3480, divided by 13 is 267.69. One ticket that waited two days
	 * makes the average look six times slower than the typical answer.
	 */
	@Test
	void theFirstResponsesGivenInThePeriod() {
		assertThat(summary(WEEK).get("firstResponseTime")).isEqualTo(json("""
				{ "count": 13, "averageMinutes": 267.7, "medianMinutes": 40.0 }"""));
	}

	/**
	 * In minutes: 30 (11), 60 (6), 120 (7), <b>240</b> (9), <b>840</b> (3), 1440 (8), 2880 (10), 4320 (4).
	 * Together 9930, divided by 8 is 1241.25. The median lies halfway between 240 and 840.
	 */
	@Test
	void theSolutionsFoundInThePeriod() {
		assertThat(summary(WEEK).get("resolutionTime")).isEqualTo(json("""
				{ "count": 8, "averageMinutes": 1241.3, "medianMinutes": 540.0 }"""));
	}

	/**
	 * Of the tickets created in the period.
	 *
	 * <p>First response: 18 without 14 (closed in time, which is no answer), 19 and 22 (still in time) = 15. Missed: 10, 15
	 * (cancelled too late), 20, 23 = 4. 4 / 15 = 26.67 %.
	 *
	 * <p>Resolution: 6 to 13 are resolved, 16, 17 and 20 are not but have missed it = 11. Missed: 10, 13, 16,
	 * 17, 20 = 5. 5 / 11 = 45.45 %.
	 */
	@Test
	void onlyDeadlinesThatWereMetOrMissedCountForTheBreachRate() {
		assertThat(summary(WEEK).get("sla")).isEqualTo(json("""
				{ "firstResponse": { "eligible": 15, "breached": 4, "breachedPercent": 26.7 },
				  "resolution": { "eligible": 11, "breached": 5, "breachedPercent": 45.5 } }"""));
	}

	/** Customers: 2, 17. System: 10, 20 twice, 23. */
	@Test
	void escalationsWithoutAnActorAreTheSystems() {
		assertThat(summary(WEEK).get("escalations")).isEqualTo(json("""
				{ "byCustomers": 2, "bySystem": 4 }"""));
	}

	/**
	 * All unfinished tickets, whenever they were created: 2, 16 to 23, 25, 26. Nobody has 2, 20, 22, 23.
	 * Missed a deadline: 2, 16, 17, 20, 23.
	 */
	@Test
	void theCurrentNumbersDoNotDependOnThePeriod() {
		JsonNode current = json("""
				{ "active": 11, "unassigned": 4, "breached": 5 }""");

		assertThat(summary(WEEK).get("current")).isEqualTo(current);
		assertThat(summary("from=2020-01-01T00:00:00Z&to=2020-02-01T00:00:00Z").get("current")).isEqualTo(current);
	}

	/**
	 * Asha: has 19 open, 17 in progress, 18 waiting; resolved 3, 6, 7, 10 in 840 + 60 + 120 + 2880 = 3900
	 * minutes. Ben: has 25 and 26 open, 16 in progress; resolved 8 and 9 in 1440 + 240. Cara is an admin and
	 * resolved 11. Dev did nothing. Eve is disabled, so their tickets 4, 13 and 21 are only in the totals.
	 */
	@Test
	void theWorkOfEveryActiveAgentAndAdmin() {
		assertThat(summary(WEEK).get("agents")).isEqualTo(json("""
				[ { "id": %d, "fullName": "Asha", "open": 1, "inProgress": 1, "waitingOnCustomer": 1, "resolved": 4,
				    "averageResolutionMinutes": 975.0 },
				  { "id": %d, "fullName": "Ben", "open": 2, "inProgress": 1, "waitingOnCustomer": 0, "resolved": 2,
				    "averageResolutionMinutes": 840.0 },
				  { "id": %d, "fullName": "Cara", "open": 0, "inProgress": 0, "waitingOnCustomer": 0, "resolved": 1,
				    "averageResolutionMinutes": 30.0 },
				  { "id": %d, "fullName": "Dev", "open": 0, "inProgress": 0, "waitingOnCustomer": 0, "resolved": 0,
				    "averageResolutionMinutes": 0.0 } ]""".formatted(people.get("Asha"), people.get("Ben"),
				people.get("Cara"), people.get("Dev"))));
	}

	@Test
	void aPeriodWithoutTicketsHasZerosEverywhere() {
		JsonNode summary = summary("from=2020-01-01T00:00:00Z&to=2020-02-01T00:00:00Z");

		assertThat(summary.get("tickets")).isEqualTo(json("""
				{ "created": 0, "resolved": 0, "closed": 0, "cancelled": 0, "backlog": 0 }"""));
		assertThat(summary.get("byStatus")).isEqualTo(json("""
				{ "OPEN": 0, "IN_PROGRESS": 0, "WAITING_ON_CUSTOMER": 0, "RESOLVED": 0, "CLOSED": 0 }"""));
		assertThat(summary.get("byPriority")).isEqualTo(json("""
				{ "LOW": 0, "MEDIUM": 0, "HIGH": 0, "URGENT": 0 }"""));
		assertThat(summary.get("byCategory").valueStream().map(category -> category.get("name").asString() + " "
				+ category.get("count")))
			.containsExactly("Billing 0", "Technical 0", "Wi-Fi 0", "Uncategorised 0");
		JsonNode noTimes = json("""
				{ "count": 0, "averageMinutes": 0.0, "medianMinutes": 0.0 }""");
		assertThat(summary.get("firstResponseTime")).isEqualTo(noTimes);
		assertThat(summary.get("resolutionTime")).isEqualTo(noTimes);
		assertThat(summary.get("sla")).isEqualTo(json("""
				{ "firstResponse": { "eligible": 0, "breached": 0, "breachedPercent": 0.0 },
				  "resolution": { "eligible": 0, "breached": 0, "breachedPercent": 0.0 } }"""));
		assertThat(summary.get("escalations")).isEqualTo(json("""
				{ "byCustomers": 0, "bySystem": 0 }"""));
		assertThat(summary.get("agents").valueStream().map(agent -> agent.get("fullName").asString() + " "
				+ agent.get("resolved")))
			.containsExactly("Asha 0", "Ben 0", "Cara 0", "Dev 0");
	}

	// --- trend ---

	/** Starts with a backlog of 4 (2, 3, 4, 5) and ends with the 11 of the summary. */
	@Test
	void theTrendPerDay() {
		JsonNode trend = trend(WEEK);

		assertThat(trend.propertyNames()).containsExactlyInAnyOrder("from", "to", "interval", "buckets");
		assertThat(trend.get("interval").asString()).isEqualTo("day");
		assertThat(trend.get("buckets").get(0)).isEqualTo(json("""
				{ "from": "2026-11-02T00:00:00Z", "to": "2026-11-03T00:00:00Z", "created": 3, "resolved": 3,
				  "cancelled": 0, "backlog": 4 }"""));
		assertThat(buckets(trend)).containsExactly(
				"2026-11-02T00:00:00Z +3 -3 -0 = 4", // created 6, 7, 8; resolved 3, 6, 7
				"2026-11-03T00:00:00Z +3 -3 -1 = 3", // created 9, 10, 11; resolved 8, 9, 11; cancelled 5
				"2026-11-04T00:00:00Z +4 -1 -1 = 5", // created 12 to 15; resolved 4; cancelled 14
				"2026-11-05T00:00:00Z +3 -1 -0 = 7", // created 16, 17, 18; resolved 10
				"2026-11-06T00:00:00Z +2 -0 -1 = 8", // created 19, 20; cancelled 15
				"2026-11-07T00:00:00Z +2 -0 -0 = 10", // created 21, 23
				"2026-11-08T00:00:00Z +1 -0 -0 = 11"); // created 22
	}

	/** 9 November: created 24, resolved 12 and 24. 10 November: created 25 and 26, resolved 13. */
	@Test
	void daysWithoutTicketsAreThereWithZeros() {
		assertThat(buckets(trend("from=2026-11-09T00:00:00Z&to=2026-11-13T00:00:00Z"))).containsExactly(
				"2026-11-09T00:00:00Z +1 -2 -0 = 10",
				"2026-11-10T00:00:00Z +2 -1 -0 = 11",
				"2026-11-11T00:00:00Z +0 -0 -0 = 11",
				"2026-11-12T00:00:00Z +0 -0 -0 = 11");
	}

	@Test
	void theTrendPerWeekStartsOnMondays() {
		JsonNode trend = trend("from=2026-10-26T00:00:00Z&to=2026-11-23T00:00:00Z&interval=week");

		assertThat(trend.get("interval").asString()).isEqualTo("week");
		assertThat(buckets(trend)).containsExactly(
				"2026-10-26T00:00:00Z +5 -1 -0 = 4", // created 1 to 5; resolved 1
				"2026-11-02T00:00:00Z +18 -8 -3 = 11", // the week of the summary
				"2026-11-09T00:00:00Z +3 -3 -0 = 11", // created 24, 25, 26; resolved 12, 13, 24
				"2026-11-16T00:00:00Z +0 -0 -0 = 11");
	}

	/**
	 * From Wednesday noon to Tuesday 10:00. 4 was resolved and 15 created exactly at the start, where the
	 * backlog is 5: 2, 4, 10, 12, 13. 13 was resolved and 26 created exactly at the end.
	 */
	@Test
	void theFirstAndLastBucketEndWithThePeriod() {
		JsonNode buckets = trend("from=2026-11-04T12:00:00Z&to=2026-11-10T10:00:00Z&interval=week").get("buckets");

		assertThat(buckets).isEqualTo(json("""
				[ { "from": "2026-11-04T12:00:00Z", "to": "2026-11-09T00:00:00Z", "created": 9, "resolved": 2,
				    "cancelled": 1, "backlog": 11 },
				  { "from": "2026-11-09T00:00:00Z", "to": "2026-11-10T10:00:00Z", "created": 2, "resolved": 2,
				    "cancelled": 0, "backlog": 11 } ]"""));
	}

	/**
	 * 14 was cancelled exactly at the start, 15 exactly at the end. Created: 15 to 20. Resolved: 4, 10.
	 * Closed: 4, 8, 14. Backlog at the start 6 (2, 4, 10, 12, 13, 14), at the end 9 (2, 12, 13, 15 to 20).
	 */
	@Test
	void cancelledAtTheStartCountsAndAtTheEndDoesNot() {
		String period = "from=2026-11-04T11:30:00Z&to=2026-11-06T12:00:00Z";

		assertThat(summary(period).get("tickets")).isEqualTo(json("""
				{ "created": 6, "resolved": 2, "closed": 3, "cancelled": 1, "backlog": 9 }"""));
		assertThat(buckets(trend(period + "&interval=week"))).containsExactly("2026-11-04T11:30:00Z +6 -2 -1 = 9");
	}

	/** In India a day starts at 18:30 UTC. */
	@Test
	void daysAreUtcDaysWhateverTheTimeZoneOfTheDatabaseConnection() {
		List<String> expected = buckets(trend(WEEK));
		jdbc.execute("set local time zone 'Asia/Kolkata'");

		assertThat(buckets(trend(WEEK))).isEqualTo(expected);
	}

	@Test
	void anEmptyPeriodHasNoBuckets() {
		assertThat(trend("from=2026-11-04T12:00:00Z&to=2026-11-04T12:00:00Z").get("buckets")).isEmpty();
	}

	// --- helpers ---

	private User person(String name, Role role) {
		User user = testUsers.create(role);
		jdbc.update("update users set full_name = ? where id = ?", name, user.getId());
		people.put(name, user.getId());
		return user;
	}

	private void category(String name, boolean active) {
		// Names are unique. A seeded category with this name gets another one until the rollback.
		jdbc.update("update categories set name = 'Seeded ' || id where lower(name) = lower(?)", name);
		categories.put(name, jdbc.queryForObject("insert into categories (name, active, created_at, updated_at) "
				+ "values (?, ?, now(), now()) returning id", Long.class, name, active));
	}

	private long ticket(String[] row) {
		Timestamp created = time(row[1]);
		Timestamp due = Timestamp.from(created.toInstant().plus(Duration.ofHours(1)));
		return jdbc.queryForObject("""
				insert into tickets (title, description, customer_id, created_at, updated_at, first_response_due_at,
				resolution_due_at, first_responded_at, resolved_at, closed_at, status, priority, category_id, assignee_id,
				first_response_breached, resolution_breached)
				values ('Ticket ' || ?, 'One row of the table.', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) returning id""",
				Long.class, row[0], people.get("customer"), created, created, due, due, time(row[2]), time(row[3]),
				time(row[4]), row[5], row[6], categories.get(row[7]), people.get(row[8]), row[9].contains("F"),
				row[9].contains("R"));
	}

	private static Stream<String[]> rows(String table) {
		return table.lines().skip(1).map(line -> line.strip().split("\\s*\\|\\s*"));
	}

	/** "2 09:30" is 2 November 2026, 09:30 UTC; "-" is null. */
	private static Timestamp time(String text) {
		if (text.equals("-")) {
			return null;
		}
		String[] parts = text.split("[ :]", 4);
		return Timestamp.from(Instant.parse("2026-11-%02dT%02d:%s:%sZ".formatted(Integer.parseInt(parts[0]),
				Integer.parseInt(parts[1]), parts[2], parts.length == 4 ? parts[3] : "00")));
	}

	private JsonNode summary(String query) {
		return get("/api/v1/reports/summary?" + query);
	}

	private JsonNode trend(String query) {
		return get("/api/v1/reports/trend?" + query);
	}

	private JsonNode get(String uri) {
		MvcTestResult result = mvc.get().uri(uri).header(HttpHeaders.AUTHORIZATION, token).exchange();
		assertThat(result).hasStatusOk();
		return json.readTree(result.getResponse().getContentAsByteArray());
	}

	/** Start, created, resolved, cancelled and the backlog at the end. */
	private static List<String> buckets(JsonNode trend) {
		return trend.get("buckets")
			.valueStream()
			.map(bucket -> "%s +%s -%s -%s = %s".formatted(bucket.get("from").asString(), bucket.get("created"),
					bucket.get("resolved"), bucket.get("cancelled"), bucket.get("backlog")))
			.toList();
	}

	private JsonNode json(String text) {
		return json.readTree(text);
	}

}
