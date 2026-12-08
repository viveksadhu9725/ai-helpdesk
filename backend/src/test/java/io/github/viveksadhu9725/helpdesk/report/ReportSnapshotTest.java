package io.github.viveksadhu9725.helpdesk.report;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.viveksadhu9725.helpdesk.IntegrationTest;
import io.github.viveksadhu9725.helpdesk.TestUsers;
import io.github.viveksadhu9725.helpdesk.report.dto.ReportSummaryResponse;
import io.github.viveksadhu9725.helpdesk.user.Role;

/** A ticket that arrives while a report is being made must be in all of its numbers or in none. */
@IntegrationTest
class ReportSnapshotTest {

	@Autowired
	private ReportService reports;

	@Autowired
	private TestUsers testUsers;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private TransactionTemplate transactions;

	/**
	 * The summary counts the tickets first, then needs the events, and counts the current tickets last. A
	 * lock on the events stops it in the middle, and the new ticket is saved while it waits.
	 */
	@Test
	void aTicketThatArrivesInBetweenIsInNoneOfTheNumbers() {
		long agentId = testUsers.create(Role.AGENT).getId();
		long customerId = testUsers.create(Role.CUSTOMER).getId();
		long before = reports.summary(agentId, null, null).current().active();

		CompletableFuture<ReportSummaryResponse> report = transactions.execute(status -> {
			jdbc.execute("lock table ticket_events in access exclusive mode");
			CompletableFuture<ReportSummaryResponse> waiting = CompletableFuture
				.supplyAsync(() -> reports.summary(agentId, null, null));
			waitForTheReport(waiting);
			CompletableFuture.runAsync(() -> insertTicket(customerId)).orTimeout(30, TimeUnit.SECONDS).join();
			return waiting;
		});

		assertThat(report.orTimeout(30, TimeUnit.SECONDS).join().current().active()).isEqualTo(before);
		assertThat(reports.summary(agentId, null, null).current().active()).isEqualTo(before + 1);
	}

	private void insertTicket(long customerId) {
		jdbc.update("""
				insert into tickets (title, description, customer_id, created_at, updated_at, first_response_due_at,
				resolution_due_at) values ('Wi-Fi is down', 'No network since morning.', ?, now(), now(),
				now() + interval '1 day', now() + interval '2 days')""", customerId);
	}

	private void waitForTheReport(CompletableFuture<?> report) {
		for (int i = 0; i < 200; i++) {
			assertThat(report).as("the report must wait for the lock").isNotDone();
			Integer waiting = jdbc.queryForObject("select count(*) from pg_stat_activity where wait_event_type = 'Lock' "
					+ "and datname = current_database() and query like '%ESCALATED%'", Integer.class);
			if (waiting != null && waiting > 0) {
				return;
			}
			// Inside a transaction PostgreSQL keeps showing the same activity until it is told to look again.
			jdbc.queryForList("select pg_stat_clear_snapshot()");
			sleep();
		}
		throw new AssertionError("The report never got to the events");
	}

	private static void sleep() {
		try {
			Thread.sleep(50);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException(ex);
		}
	}

}
