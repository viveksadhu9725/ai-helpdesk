package io.github.viveksadhu9725.helpdesk.ticket;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.annotation.Transactional;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.github.viveksadhu9725.helpdesk.IntegrationTest;
import io.github.viveksadhu9725.helpdesk.TestUsers;
import io.github.viveksadhu9725.helpdesk.user.Role;
import jakarta.persistence.EntityManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The ticket list with 500 tickets: right results, no extra queries, and the indexes of migration
 * V9 in use. Also the search of the breach job, which needs many finished tickets to be worth testing.
 *
 * <p>Each test runs in one transaction that is rolled back, so the tickets never reach the tests
 * that share this database. MockMvc handles requests on the test's own thread, so they run inside
 * that transaction and see the tickets.
 */
@IntegrationTest
@Transactional
class TicketListPerformanceTest {

	private static final int TICKETS = 500;

	private static final int PEOPLE = 25;

	/** Of 25 tickets, one each; the other 21 are closed. */
	private static final List<String> ACTIVE = List.of("OPEN", "IN_PROGRESS", "WAITING_ON_CUSTOMER", "RESOLVED");

	private static final String[] PRIORITIES = { "LOW", "MEDIUM", "HIGH", "URGENT" };

	private static final Instant NEWEST = Instant.parse("2026-12-01T12:00:00Z");

	@Autowired
	private MockMvcTester mvc;

	@Autowired
	private TestUsers testUsers;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private JsonMapper json;

	@Autowired
	private EntityManager entityManager;

	@Autowired
	private SlaBreachService breaches;

	private String token;

	private long agentId;

	/**
	 * Ticket i is i minutes older than the newest one. Every 25th ticket is open and most are
	 * closed, as in a real help desk. Every 50th is about a projector (and open), every 100th missed
	 * a deadline.
	 */
	@BeforeEach
	void fiveHundredTickets() {
		// Only inside this transaction: tickets of other tests would change the numbers above.
		jdbc.execute("truncate tickets cascade");
		List<Long> customers = new ArrayList<>();
		List<Long> agents = new ArrayList<>();
		for (int i = 0; i < PEOPLE; i++) {
			customers.add(testUsers.create(Role.CUSTOMER).getId());
			agents.add(testUsers.create(Role.AGENT).getId());
		}
		agentId = agents.getFirst();
		token = testUsers.bearer(Role.AGENT);
		List<Long> categories = jdbc.queryForList("select id from categories order by id limit 6", Long.class);

		List<Object[]> rows = new ArrayList<>();
		for (int i = 0; i < TICKETS; i++) {
			Timestamp createdAt = Timestamp.from(NEWEST.minus(Duration.ofMinutes(i)));
			rows.add(new Object[] { i % 50 == 0 ? "Projector " + i + " is dark" : "Request " + i + " about my account",
					"I noticed this on Monday and it still happens today. ".repeat(10) + "Reference " + i,
					i % 25 < ACTIVE.size() ? ACTIVE.get(i % 25) : "CLOSED", PRIORITIES[i % PRIORITIES.length],
					categories.get(i % categories.size()), customers.get(i % PEOPLE), agents.get(i % PEOPLE),
					i % 100 == 0, createdAt, createdAt, createdAt, createdAt });
		}
		jdbc.batchUpdate("""
				insert into tickets (title, description, status, priority, category_id, customer_id, assignee_id,
				resolution_breached, first_response_due_at, resolution_due_at, created_at, updated_at)
				values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""", rows);
	}

	@Test
	void aFilteredAndSearchedPageHasTheRightTickets() {
		// Projector tickets are 0, 50, 100, ...: ten in all, newest first, all open.
		JsonNode page = body(list("status=OPEN&q=projector&createdFrom=2026-12-01T00:00:00Z&size=4&page=1"));

		assertThat(page.get("totalElements").asLong()).isEqualTo(10);
		assertThat(page.get("totalPages").asInt()).isEqualTo(3);
		assertThat(page.get("content").valueStream().map(ticket -> ticket.get("title").asString()))
			.containsExactly("Projector 200 is dark", "Projector 250 is dark", "Projector 300 is dark",
					"Projector 350 is dark");
	}

	@Test
	void aLargerPageDoesNotRunMoreQueries() {
		// The caller, the page, the total and the comment counts of the page.
		assertThat(statementsFor("status=OPEN&status=CLOSED&q=account&size=5", 5)).isEqualTo(4);
		assertThat(statementsFor("status=OPEN&status=CLOSED&q=account&size=100", 100)).isEqualTo(4);
	}

	/**
	 * Reading all of 500 short tickets is about as cheap as any index, so PostgreSQL's free choice
	 * would be a coin toss here. The plan tests switch off reading the whole table. An index then
	 * only shows up if it can really answer the query.
	 */
	@Test
	void indexesReturnFilteredListsAlreadySorted() {
		collectStatistics();
		jdbc.execute("set local enable_seqscan = off");
		jdbc.execute("set local enable_bitmapscan = off");
		jdbc.execute("set local enable_sort = off");

		assertThat(planOf("status=OPEN", "OPEN")).contains("Index Scan using tickets_status_created_at_idx")
			.doesNotContain("Sort");
		assertThat(planOf("assigneeId=" + agentId, agentId))
			.contains("Index Scan using tickets_assignee_id_created_at_idx")
			.doesNotContain("Sort");
		assertThat(planOf("breached=true")).contains("Index Scan using tickets_breached_idx").doesNotContain("Sort");
	}

	/** See above. Trigram indexes only support bitmap scans, so plain index scans are off as well. */
	@Test
	void theTextSearchCanUseItsIndexes() {
		collectStatistics();
		jdbc.execute("set local enable_seqscan = off");
		jdbc.execute("set local enable_indexscan = off");

		assertThat(planOf("q=projector", "%projector%", "%projector%"))
			.contains("Bitmap Index Scan on tickets_text_search_idx");
		assertThat(planOf("q=HD-1042", "%HD-1042%", "%HD-1042%", "HD-1042%")).contains(
				"Bitmap Index Scan on tickets_text_search_idx", "Bitmap Index Scan on tickets_number_prefix_idx");
	}

	/** Runs every minute, so it must not read all the finished tickets. */
	@Test
	void theSearchForMissedDeadlinesOnlyReadsActiveTickets() {
		collectStatistics();
		jdbc.execute("set local enable_seqscan = off");

		String sql = sqlOf(() -> breaches.findOverdue(0, 100)).getFirst();

		Timestamp now = Timestamp.from(NEWEST);
		assertThat(String.join("\n", jdbc.queryForList("explain " + sql, String.class, 0, now, now, 100)))
			.contains("tickets_active_idx");
	}

	/** What autovacuum does in a running system: collect statistics and tidy the text index. */
	private void collectStatistics() {
		// The joined tables too: without their statistics the plan depends on whether autovacuum ran.
		jdbc.execute("analyze tickets, users, categories");
		jdbc.queryForObject("select gin_clean_pending_list('tickets_text_search_idx')", Long.class);
	}

	/**
	 * How PostgreSQL runs the page query of this request. Explains the SQL that Hibernate really
	 * sent, so the test notices when the application stops writing it in a way the index supports.
	 *
	 * @param parameters the values for the question marks in that SQL, without offset and page size
	 */
	private String planOf(String query, Object... parameters) {
		List<Object> values = new ArrayList<>(List.of(parameters));
		values.addAll(List.of(0, 20));
		String sql = sqlOf(() -> assertThat(list(query)).hasStatusOk()).stream()
			.filter(statement -> statement.contains("order by"))
			.findFirst()
			.orElseThrow();
		return String.join("\n", jdbc.queryForList("explain " + sql, String.class, values.toArray()));
	}

	private static List<String> sqlOf(Runnable action) {
		Logger logger = (Logger) LoggerFactory.getLogger("org.hibernate.SQL");
		Level before = logger.getLevel();
		ListAppender<ILoggingEvent> statements = new ListAppender<>();
		statements.start();
		logger.addAppender(statements);
		logger.setAdditive(false);
		logger.setLevel(Level.DEBUG);
		try {
			action.run();
		}
		finally {
			logger.setLevel(before);
			logger.setAdditive(true);
			logger.detachAppender(statements);
		}
		return statements.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
	}

	/** How many SQL statements Hibernate prepares for one list request. */
	private long statementsFor(String query, int expectedTickets) {
		Statistics statistics = entityManager.getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();
		statistics.setStatisticsEnabled(true);
		try {
			statistics.clear();
			MvcTestResult result = list(query);
			long statements = statistics.getPrepareStatementCount();
			assertThat(body(result).get("content")).hasSize(expectedTickets);
			return statements;
		}
		finally {
			statistics.setStatisticsEnabled(false);
		}
	}

	private MvcTestResult list(String query) {
		// The test's transaction keeps loaded entities. Without this, the users would come from memory
		// and hide extra queries.
		entityManager.clear();
		return mvc.get().uri("/api/v1/tickets?" + query).header(HttpHeaders.AUTHORIZATION, token).exchange();
	}

	private JsonNode body(MvcTestResult result) {
		assertThat(result).hasStatusOk();
		return json.readTree(result.getResponse().getContentAsByteArray());
	}

}
