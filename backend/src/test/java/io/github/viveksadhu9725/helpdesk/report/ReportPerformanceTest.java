package io.github.viveksadhu9725.helpdesk.report;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.github.viveksadhu9725.helpdesk.IntegrationTest;
import io.github.viveksadhu9725.helpdesk.TestUsers;
import io.github.viveksadhu9725.helpdesk.user.Role;

/**
 * Both reports over 20,000 tickets: always the same number of queries, and fast enough for a page that
 * somebody waits for. Rolled back, like ReportNumbersTest.
 */
@IntegrationTest
@Transactional
class ReportPerformanceTest {

	private static final Instant FROM = Instant.parse("2026-01-01T00:00:00Z");

	private static final Instant TO = Instant.parse("2027-01-01T00:00:00Z");

	/** Normally well below 0.2 seconds. The room is for a slow CI machine; reading tickets one by one would not fit. */
	private static final Duration LIMIT = Duration.ofSeconds(3);

	@Autowired
	private ReportService reports;

	@Autowired
	private TestUsers testUsers;

	@Autowired
	private JdbcTemplate jdbc;

	private long agentId;

	@BeforeEach
	void noTickets() {
		jdbc.execute("truncate tickets cascade");
		agentId = testUsers.create(Role.AGENT).getId();
	}

	@Test
	void theNumberOfQueriesDoesNotDependOnTheData() {
		assertThat(queriesOf(() -> reports.summary(agentId, FROM, TO))).hasSize(11);
		assertThat(queriesOf(() -> reports.trend(agentId, FROM, TO, "day"))).hasSize(2);

		twentyThousandTickets();

		assertThat(queriesOf(() -> reports.summary(agentId, FROM, TO))).hasSize(11);
		assertThat(queriesOf(() -> reports.trend(agentId, FROM, TO, "day"))).hasSize(2);
	}

	@Test
	void aYearWith20000TicketsIsFast() {
		twentyThousandTickets();

		Instant start = Instant.now();
		assertThat(reports.summary(agentId, FROM, TO).tickets().created()).isEqualTo(20_000);
		Instant summaryDone = Instant.now();
		assertThat(reports.trend(agentId, FROM, TO, "day").buckets()).hasSize(365);
		Instant trendDone = Instant.now();

		assertThat(Duration.between(start, summaryDone)).isLessThan(LIMIT);
		assertThat(Duration.between(summaryDone, trendDone)).isLessThan(LIMIT);
	}

	/** Spread over the year, for 50 agents, one in 20 still active. */
	private void twentyThousandTickets() {
		long customerId = testUsers.create(Role.CUSTOMER).getId();
		for (int i = 0; i < 50; i++) {
			testUsers.create(Role.AGENT);
		}
		jdbc.update("""
				with agents as (select array_agg(id) as ids from users where role = 'AGENT' and active),
				     groups as (select array_agg(id) as ids from categories)
				insert into tickets (title, description, customer_id, status, priority, category_id, assignee_id,
				  created_at, updated_at, first_response_due_at, resolution_due_at, first_responded_at, resolved_at)
				select 'Request ' || n, 'About my account.', ?, case when n % 20 = 0 then 'OPEN' else 'RESOLVED' end,
				  (array['LOW', 'MEDIUM', 'HIGH', 'URGENT'])[1 + n % 4], groups.ids[1 + n % cardinality(groups.ids)],
				  agents.ids[1 + n % cardinality(agents.ids)], at, at, at, at,
				  case when n % 20 > 0 then at + interval '1 hour' end,
				  case when n % 20 > 0 then at + interval '5 hours' end
				from agents, groups, generate_series(0, 19999) as n,
				  lateral (select timestamptz '2026-01-01T00:00:00Z' + n * interval '26 minutes' as at) as times""",
				customerId);
	}

	/** The SQL that goes through JdbcClient. The one query for the caller goes through Hibernate. */
	private static List<String> queriesOf(Runnable report) {
		Logger logger = (Logger) LoggerFactory.getLogger(JdbcTemplate.class);
		Level before = logger.getLevel();
		ListAppender<ILoggingEvent> events = new ListAppender<>();
		events.start();
		logger.addAppender(events);
		logger.setAdditive(false);
		logger.setLevel(Level.DEBUG);
		try {
			report.run();
		}
		finally {
			logger.setLevel(before);
			logger.setAdditive(true);
			logger.detachAppender(events);
		}
		return events.list.stream()
			.filter(event -> event.getThreadName().equals(Thread.currentThread().getName()))
			.map(ILoggingEvent::getFormattedMessage)
			.filter(message -> message.startsWith("Executing prepared SQL statement"))
			.toList();
	}

}
