package io.github.viveksadhu9725.helpdesk.ticket;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

import io.github.viveksadhu9725.helpdesk.IntegrationTest;
import io.github.viveksadhu9725.helpdesk.MutableClock;
import io.github.viveksadhu9725.helpdesk.TestUsers;
import io.github.viveksadhu9725.helpdesk.report.ReportService;
import io.github.viveksadhu9725.helpdesk.report.dto.ReportSummaryResponse;
import io.github.viveksadhu9725.helpdesk.report.dto.ReportSummaryResponse.BreachRate;
import io.github.viveksadhu9725.helpdesk.report.dto.ReportSummaryResponse.CurrentTickets;
import io.github.viveksadhu9725.helpdesk.report.dto.ReportSummaryResponse.Escalations;
import io.github.viveksadhu9725.helpdesk.report.dto.ReportSummaryResponse.TicketCounts;
import io.github.viveksadhu9725.helpdesk.report.dto.ReportSummaryResponse.TimeTaken;
import io.github.viveksadhu9725.helpdesk.ticket.dto.ChangeStatusRequest;
import io.github.viveksadhu9725.helpdesk.ticket.dto.CreateTicketRequest;
import io.github.viveksadhu9725.helpdesk.ticket.dto.EscalateTicketRequest;
import io.github.viveksadhu9725.helpdesk.user.Role;
import io.github.viveksadhu9725.helpdesk.user.User;

/**
 * The reports count what the workflow and the jobs really write. The tickets go through the services, the
 * test moves the clock. ReportNumbersTest has the exact rules, with tickets written by SQL.
 *
 * <p>The same annotations as TicketJobsTest, so both share one context and database.
 */
@IntegrationTest
@Import(TicketJobsTest.ClockConfiguration.class)
@TestPropertySource(properties = "helpdesk.jobs.page-size=2")
class TicketReportTest {

	private static final Instant START = Instant.parse("2026-12-08T09:00:00Z");

	@Autowired
	private ReportService reports;

	@Autowired
	private TicketService tickets;

	@Autowired
	private SlaBreachJob breachJob;

	@Autowired
	private TicketAutoCloseJob autoCloseJob;

	@Autowired
	private TestUsers testUsers;

	@Autowired
	private MutableClock clock;

	@Autowired
	private JdbcTemplate jdbc;

	private User customer;

	private User agent;

	@BeforeEach
	void noTickets() {
		jdbc.update("delete from tickets");
		jdbc.update("delete from app_settings");
		clock.setInstant(START);
		customer = testUsers.create(Role.CUSTOMER);
		agent = testUsers.create(Role.AGENT);
	}

	@Test
	void aSolvedTicketThatClosesByItselfIsResolvedAndClosed() {
		long id = create();
		clock.advance(Duration.ofMinutes(10));
		move(agent, id, TicketStatus.IN_PROGRESS);
		clock.advance(Duration.ofMinutes(50));
		move(agent, id, TicketStatus.RESOLVED);
		clock.advance(Duration.ofDays(3));
		autoCloseJob.run();

		ReportSummaryResponse summary = summaryUntilNow();

		assertThat(summary.tickets()).isEqualTo(new TicketCounts(1, 1, 1, 0, 0));
		assertThat(summary.firstResponseTime()).isEqualTo(new TimeTaken(1, 10, 10));
		assertThat(summary.resolutionTime()).isEqualTo(new TimeTaken(1, 60, 60));
		assertThat(summary.sla().firstResponse()).isEqualTo(new BreachRate(1, 0, 0));
		assertThat(summary.sla().resolution()).isEqualTo(new BreachRate(1, 0, 0));
	}

	@Test
	void aCancelledTicketIsClosedButNotResolved() {
		long id = create();
		clock.advance(Duration.ofMinutes(5));
		move(customer, id, TicketStatus.CLOSED);

		ReportSummaryResponse summary = summaryUntilNow();

		assertThat(summary.tickets()).isEqualTo(new TicketCounts(1, 0, 1, 1, 0));
		assertThat(summary.sla().firstResponse()).isEqualTo(new BreachRate(0, 0, 0));
	}

	/** The status change of an admin is saved as a first response (D44), but nobody was helped. */
	@Test
	void closingATicketIsNoAnswerToIt() {
		long id = create();
		clock.advance(Duration.ofMinutes(5));
		move(testUsers.create(Role.ADMIN), id, TicketStatus.CLOSED);

		ReportSummaryResponse summary = summaryUntilNow();

		assertThat(summary.tickets()).isEqualTo(new TicketCounts(1, 0, 1, 1, 0));
		assertThat(summary.firstResponseTime()).isEqualTo(new TimeTaken(0, 0, 0));
		assertThat(summary.sla().firstResponse()).isEqualTo(new BreachRate(0, 0, 0));
	}

	/** Only the solution that holds counts, also for the time before it was reopened. */
	@Test
	void aReopenedTicketIsNotResolvedAndBackInTheBacklog() {
		long id = create();
		move(agent, id, TicketStatus.IN_PROGRESS);
		clock.advance(Duration.ofMinutes(60));
		move(agent, id, TicketStatus.RESOLVED);
		clock.advance(Duration.ofMinutes(1));
		Instant whileResolved = clock.instant();
		assertThat(summaryUntilNow().tickets()).isEqualTo(new TicketCounts(1, 1, 0, 0, 0));

		move(customer, id, TicketStatus.IN_PROGRESS);
		clock.advance(Duration.ofMinutes(29));
		assertThat(summaryUntilNow().tickets()).isEqualTo(new TicketCounts(1, 0, 0, 0, 1));
		assertThat(reports.summary(agent.getId(), START, whileResolved).tickets().backlog()).isEqualTo(1);
		assertThat(summaryUntilNow().sla().resolution()).as("running again").isEqualTo(new BreachRate(0, 0, 0));

		move(agent, id, TicketStatus.RESOLVED);
		assertThat(summaryUntilNow().resolutionTime()).isEqualTo(new TimeTaken(1, 90, 90));
	}

	/** The customer raises it to HIGH. After 480 minutes both deadlines have passed, and the job raises it to URGENT. */
	@Test
	void theCustomersEscalationAndTheSystemsAreCountedApart() {
		long id = create();
		tickets.escalate(customer.getId(), id, new EscalateTicketRequest("The exam is tomorrow."));
		clock.advance(Duration.ofMinutes(480));
		breachJob.run();

		ReportSummaryResponse summary = summaryUntilNow();

		assertThat(summary.escalations()).isEqualTo(new Escalations(1, 1));
		assertThat(summary.sla().firstResponse()).isEqualTo(new BreachRate(1, 1, 100));
		assertThat(summary.current()).isEqualTo(new CurrentTickets(1, 1, 1));
	}

	/** The end is not part of a period, so this one ends a moment after now. */
	private ReportSummaryResponse summaryUntilNow() {
		return reports.summary(agent.getId(), START, clock.instant().plus(1, ChronoUnit.MICROS));
	}

	private long create() {
		return tickets
			.create(customer.getId(), new CreateTicketRequest("Wi-Fi is down", "No network since morning.", null, null,
					null))
			.id();
	}

	private void move(User actor, long id, TicketStatus to) {
		tickets.changeStatus(actor.getId(), id, new ChangeStatusRequest(to, null, null));
	}

}
