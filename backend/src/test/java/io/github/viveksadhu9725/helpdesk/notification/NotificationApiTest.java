package io.github.viveksadhu9725.helpdesk.notification;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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

/** Reading notifications, against a real database. Who gets which ones is in TicketNotificationTest. */
@IntegrationTest
class NotificationApiTest {

	private static final String URL = "/api/v1/notifications";

	private static final Instant START = Instant.parse("2026-12-08T10:00:00Z");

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

	private User user;

	private String token;

	private User other;

	@BeforeEach
	void twoUsers() {
		user = testUsers.create(Role.CUSTOMER);
		token = testUsers.bearer(user);
		other = testUsers.create(Role.CUSTOMER);
	}

	// --- the list ---

	@Test
	void aNotificationShowsWhatHappenedWhereAndWhen() {
		long ticketId = ticket();
		jdbc.update("insert into notifications (user_id, ticket_id, type, message, created_at) values (?, ?, ?, ?, ?)",
				user.getId(), ticketId, "TEAM_REPLIED", "Ravi replied.", Timestamp.from(START));

		JsonNode notification = ok(get(URL)).get("content").get(0);

		assertThat(notification.propertyNames()).containsExactlyInAnyOrder("id", "type", "message", "ticketId",
				"readAt", "createdAt");
		assertThat(notification.get("type").asString()).isEqualTo("TEAM_REPLIED");
		assertThat(notification.get("message").asString()).isEqualTo("Ravi replied.");
		assertThat(notification.get("ticketId").asLong()).isEqualTo(ticketId);
		assertThat(notification.get("readAt").isNull()).isTrue();
		assertThat(notification.get("createdAt").asString()).isEqualTo("2026-12-08T10:00:00Z");
	}

	@Test
	void theNewestComeFirstInPages() {
		insert(user, "second", 2, false);
		insert(user, "first", 1, false);
		insert(user, "third", 3, true);

		assertThat(messages("")).containsExactly("third", "second", "first");
		assertThat(messages("?size=2")).containsExactly("third", "second");
		assertThat(messages("?size=2&page=1")).containsExactly("first");
		JsonNode page = ok(get(URL + "?size=2"));
		assertThat(page.get("totalElements").asLong()).isEqualTo(3);
		assertThat(page.get("totalPages").asLong()).isEqualTo(2);
	}

	@Test
	void unreadLeavesOutTheReadOnes() {
		insert(user, "read", 2, true);
		insert(user, "new", 1, false);

		assertThat(messages("?unread=true")).containsExactly("new");
		assertThat(ok(get(URL + "?unread=true")).get("totalElements").asLong()).isEqualTo(1);
		assertThat(messages("?unread=false")).containsExactly("read", "new");
	}

	@Test
	void everybodySeesOnlyTheirOwn() {
		insert(other, "not for you", 1, false);

		assertThat(messages("")).isEmpty();
		assertThat(messages("?unread=true")).isEmpty();
		assertThat(unreadCount()).isZero();
	}

	@Test
	void badParametersAreRefused() {
		for (String query : List.of("?page=-1", "?size=0", "?unread=maybe", "?unread=true&unread=false",
				"?page=0&page=1")) {
			assertProblem(get(URL + query), HttpStatus.BAD_REQUEST, "VALIDATION_FAILED");
		}
	}

	@Test
	void moreNotificationsDoNotRunMoreQueries() {
		for (int i = 0; i < 11; i++) {
			long ticketId = ticket();
			jdbc.update("insert into notifications (user_id, ticket_id, type, message, created_at) "
					+ "values (?, ?, 'TEAM_REPLIED', 'Ravi replied.', ?)", user.getId(), ticketId,
					Timestamp.from(START));
		}

		// The caller, the page and the total.
		assertThat(statementsFor(URL + "?size=2")).isEqualTo(3);
		assertThat(statementsFor(URL + "?size=10")).isEqualTo(3);
	}

	// --- the count ---

	@Test
	void theCountIsTheNumberOfUnreadOnes() {
		assertThat(unreadCount()).isZero();
		insert(user, "one", 1, false);
		insert(user, "two", 2, false);
		insert(user, "read", 3, true);

		assertThat(unreadCount()).isEqualTo(2);
	}

	/** The caller and the count. */
	@Test
	void theCountIsCheap() {
		insert(user, "one", 1, false);

		assertThat(statementsFor(URL + "/unread-count")).isEqualTo(2);
	}

	// --- reading ---

	@Test
	void readingMarksOne() {
		long id = insert(user, "one", 1, false);
		insert(user, "two", 2, false);

		assertThat(post("/" + id + "/read")).hasStatus(HttpStatus.NO_CONTENT);

		assertThat(messages("?unread=true")).containsExactly("two");
		assertThat(unreadCount()).isEqualTo(1);
	}

	@Test
	void readingAgainKeepsTheFirstTime() {
		long id = insert(user, "one", 1, false);
		post("/" + id + "/read");
		Timestamp first = readAt(id);

		assertThat(post("/" + id + "/read")).hasStatus(HttpStatus.NO_CONTENT);

		assertThat(first).isNotNull();
		assertThat(readAt(id)).isEqualTo(first);
	}

	@Test
	void somebodyElsesNotificationDoesNotExist() {
		long id = insert(other, "not for you", 1, false);

		assertProblem(post("/" + id + "/read"), HttpStatus.NOT_FOUND, "NOT_FOUND");
		assertProblem(post("/999999999/read"), HttpStatus.NOT_FOUND, "NOT_FOUND");

		assertThat(readAt(id)).isNull();
	}

	@Test
	void readingAllMarksOnlyMyOwnAndOnlyOnce() {
		long old = insert(user, "old", 1, true);
		long mine = insert(user, "new", 2, false);
		long theirs = insert(other, "not for you", 1, false);
		Timestamp oldReadAt = readAt(old);

		assertThat(post("/read-all")).hasStatus(HttpStatus.NO_CONTENT);
		Timestamp first = readAt(mine);
		assertThat(post("/read-all")).hasStatus(HttpStatus.NO_CONTENT);

		assertThat(unreadCount()).isZero();
		assertThat(first).isNotNull();
		assertThat(readAt(mine)).isEqualTo(first);
		assertThat(readAt(old)).isEqualTo(oldReadAt);
		assertThat(readAt(theirs)).isNull();
	}

	// --- who ---

	@Test
	void onlySignedInActiveUsers() {
		long id = insert(user, "one", 1, false);
		String disabled = token;
		jdbc.update("update users set active = false where id = ?", user.getId());
		for (String access : new String[] { null, disabled }) {
			token = access;
			assertProblem(get(URL), HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
			assertProblem(get(URL + "/unread-count"), HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
			assertProblem(post("/" + id + "/read"), HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
			assertProblem(post("/read-all"), HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
		}
		assertThat(readAt(id)).isNull();
	}

	// --- helpers ---

	private long insert(User recipient, String message, int second, boolean read) {
		Timestamp at = Timestamp.from(START.plusSeconds(second));
		return jdbc.queryForObject("insert into notifications (user_id, type, message, created_at, read_at) "
				+ "values (?, 'TEAM_REPLIED', ?, ?, ?) returning id", Long.class, recipient.getId(), message, at,
				read ? at : null);
	}

	private long ticket() {
		return jdbc.queryForObject("""
				insert into tickets (title, description, customer_id, first_response_due_at, resolution_due_at,
				created_at, updated_at) values ('Wi-Fi is down', 'No network since morning.', ?, now() + interval '1 day',
				now() + interval '2 days', now(), now()) returning id""", Long.class, user.getId());
	}

	private Timestamp readAt(long id) {
		return jdbc.queryForObject("select read_at from notifications where id = ?", Timestamp.class, id);
	}

	private List<String> messages(String query) {
		return ok(get(URL + query)).get("content")
			.valueStream()
			.map(notification -> notification.get("message").asString())
			.toList();
	}

	private long unreadCount() {
		return ok(get(URL + "/unread-count")).get("unreadCount").asLong();
	}

	private MvcTestResult get(String uri) {
		return send(HttpMethod.GET, uri);
	}

	private MvcTestResult post(String action) {
		return send(HttpMethod.POST, URL + action);
	}

	private MvcTestResult send(HttpMethod method, String uri) {
		var request = mvc.method(method).uri(uri);
		if (token != null) {
			request = request.header(HttpHeaders.AUTHORIZATION, token);
		}
		return request.exchange();
	}

	private long statementsFor(String uri) {
		Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
		statistics.setStatisticsEnabled(true);
		try {
			statistics.clear();
			ok(get(uri));
			return statistics.getPrepareStatementCount();
		}
		finally {
			statistics.setStatisticsEnabled(false);
		}
	}

	private JsonNode ok(MvcTestResult result) {
		assertThat(result).hasStatusOk();
		return json.readTree(result.getResponse().getContentAsByteArray());
	}

	private static void assertProblem(MvcTestResult result, HttpStatus status, String code) {
		assertThat(result).hasStatus(status).hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
		assertThat(result).bodyJson().extractingPath("$.code").isEqualTo(code);
	}

}
