package io.github.viveksadhu9725.helpdesk.ticket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.context.event.EventListener;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.viveksadhu9725.helpdesk.CapturingMailSender;
import io.github.viveksadhu9725.helpdesk.IntegrationTest;
import io.github.viveksadhu9725.helpdesk.MutableClock;
import io.github.viveksadhu9725.helpdesk.sla.Priority;
import io.github.viveksadhu9725.helpdesk.ticket.dto.AssignTicketRequest;
import io.github.viveksadhu9725.helpdesk.ticket.dto.ChangeStatusRequest;
import io.github.viveksadhu9725.helpdesk.ticket.dto.CreateCommentRequest;
import io.github.viveksadhu9725.helpdesk.ticket.dto.CreateTicketRequest;
import io.github.viveksadhu9725.helpdesk.ticket.dto.EscalateTicketRequest;
import io.github.viveksadhu9725.helpdesk.ticket.dto.UpdateTicketRequest;
import io.github.viveksadhu9725.helpdesk.user.Role;
import io.github.viveksadhu9725.helpdesk.user.User;
import io.github.viveksadhu9725.helpdesk.user.UserRepository;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;

/**
 * Who is told what when something happens to a ticket, with the real services, jobs and database. Only
 * the mail server is replaced. Every test of a rule checks everybody who was told, so it also fails
 * when somebody hears about something that is none of their business.
 *
 * <p>The clock, and emails being switched on, make this a context of its own with its own database.
 */
@IntegrationTest
@Import(TicketNotificationTest.Configuration.class)
@TestPropertySource(properties = { "helpdesk.mail.enabled=true", "helpdesk.mail.retry-delay=1ms" })
@ExtendWith(OutputCaptureExtension.class)
class TicketNotificationTest {

	private static final Instant START = Instant.parse("2026-12-08T09:00:00Z");

	@TestConfiguration(proxyBeanMethods = false)
	static class Configuration {

		@Bean
		@Primary
		MutableClock testClock() {
			return new MutableClock(START);
		}

		@Bean
		CapturingMailSender mailSender() {
			return new CapturingMailSender();
		}

		@Bean
		Actions actions() {
			return new Actions();
		}

	}

	/** Remembers the events the notifications are made from, so a test can deliver one again. */
	static class Actions {

		final List<TicketAction> published = new CopyOnWriteArrayList<>();

		@EventListener
		void remember(TicketAction action) {
			published.add(action);
		}

	}

	@Autowired
	private TicketService tickets;

	@Autowired
	private TicketCommentService comments;

	@Autowired
	private SlaBreachJob breachJob;

	@Autowired
	private TicketAutoCloseJob autoCloseJob;

	@Autowired
	private UserRepository users;

	@Autowired
	private MutableClock clock;

	@Autowired
	private CapturingMailSender mails;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private TransactionTemplate transactions;

	@Autowired
	@Qualifier("notificationExecutor")
	private ThreadPoolTaskExecutor notificationExecutor;

	@Autowired
	@Qualifier("mailExecutor")
	private ThreadPoolTaskExecutor mailExecutor;

	private User customer;

	private User agent;

	private User colleague;

	private User admin;

	private User otherAdmin;

	@BeforeEach
	void nobodyElse() {
		waitForNotifications();
		jdbc.update("delete from tickets");
		jdbc.update("update users set active = false");
		clock.setInstant(START);
		customer = user("Asha", Role.CUSTOMER);
		agent = user("Ravi", Role.AGENT);
		colleague = user("Meera", Role.AGENT);
		admin = user("Nila", Role.ADMIN);
		otherAdmin = user("Omar", Role.ADMIN);
		mails.reset();
	}

	@AfterEach
	void nothingIsBroken() {
		jdbc.execute("alter table notifications drop constraint if exists broken_on_purpose");
	}

	// --- what the customer is told ---

	@Test
	void theCustomerHearsThatSomebodyHasTheirTicket() {
		long id = create();

		assign(agent, id, agent);

		assertTold("Asha AGENT_ASSIGNED: Ravi is now looking after your ticket " + number(id) + ".");
		assertMailed();
	}

	@Test
	void theCustomerHearsThatWorkHasStartedOnceAlthoughItIsAlsoAssigned() {
		long id = create();

		move(agent, id, TicketStatus.IN_PROGRESS);

		assertTold("Asha TICKET_IN_PROGRESS: Ravi is working on your ticket " + number(id) + ".");
		assertMailed();
	}

	@Test
	void theCustomerHearsAboutAnAnswer() {
		long id = assigned();

		comment(agent, id, false);

		assertTold("Asha TEAM_REPLIED: Ravi replied to your ticket " + number(id) + ".");
		assertMailed("Asha");
	}

	@Test
	void theCustomerHearsThatTheTeamWaitsForThem() {
		long id = started();

		move(agent, id, TicketStatus.WAITING_ON_CUSTOMER);

		assertTold("Asha TICKET_WAITING: Ravi needs your answer on ticket " + number(id) + ".");
		assertMailed("Asha");
	}

	@Test
	void theCustomerHearsThatTheirTicketIsResolved() {
		long id = started();

		move(agent, id, TicketStatus.RESOLVED);

		assertTold("Asha TICKET_RESOLVED: Ravi resolved your ticket " + number(id) + ".");
		assertMailed("Asha");
	}

	/** The comment that says why belongs to it. */
	@Test
	void anAutomaticallyClosedTicketGivesExactlyOneNotification() {
		long id = resolved();
		clock.advance(Duration.ofDays(3));

		autoCloseJob.run();

		assertTold("Asha TICKET_AUTO_CLOSED: Your ticket " + number(id)
				+ " was closed, because we have not heard from you.");
		assertMailed();
	}

	@Test
	void theCustomerHearsThatAnAdminClosedTheirTicket() {
		long id = create();

		move(admin, id, TicketStatus.CLOSED);

		assertTold("Asha TICKET_CLOSED: Nila closed your ticket " + number(id) + ".");
		assertMailed("Asha");
	}

	@Test
	void aStatusChangeWithANoteIsOneNotification() {
		long id = started();

		tickets.changeStatus(agent.getId(), id, new ChangeStatusRequest(TicketStatus.RESOLVED, "New router.", false));

		assertTold("Asha TICKET_RESOLVED: Ravi resolved your ticket " + number(id) + ".");
		assertMailed("Asha");
	}

	/** Otherwise "On it, please restart your laptop" would arrive without an email. */
	@Test
	void anAnswerCountsMoreThanTheStartOfTheWork() {
		long id = create();

		tickets.changeStatus(agent.getId(), id, new ChangeStatusRequest(TicketStatus.IN_PROGRESS, "On it.", false));

		assertTold("Asha TEAM_REPLIED: Ravi replied to your ticket " + number(id) + ".");
	}

	/** "Which room?" needs an answer, so that is what the customer should read first. */
	@Test
	void aQuestionOfTheTeamIsAboutTheAnswerItNeeds() {
		long id = started();

		tickets.changeStatus(agent.getId(), id,
				new ChangeStatusRequest(TicketStatus.WAITING_ON_CUSTOMER, "Which room?", false));

		assertTold("Asha TICKET_WAITING: Ravi needs your answer on ticket " + number(id) + ".");
	}

	@Test
	void closingWithALastWordIsAboutTheClosing() {
		long id = create();

		tickets.changeStatus(admin.getId(), id, new ChangeStatusRequest(TicketStatus.CLOSED, "A duplicate.", false));

		assertTold("Asha TICKET_CLOSED: Nila closed your ticket " + number(id) + ".");
	}

	/** A former customer who works for the team now. The old ticket is still theirs. */
	@Test
	void aCustomerWhoJoinedTheTeamStillHearsAboutTheirTicket() {
		long id = assigned();
		jdbc.update("update users set role = 'AGENT' where id = ?", customer.getId());

		comment(agent, id, false);

		assertTold("Asha TEAM_REPLIED: Ravi replied to your ticket " + number(id) + ".");
	}

	// --- what the assignee is told ---

	@Test
	void theAssigneeHearsThatATicketIsTheirs() {
		long id = create();

		assign(admin, id, agent);

		assertTold("Ravi ASSIGNED_TO_YOU: Nila assigned ticket " + number(id) + " to you.",
				"Asha AGENT_ASSIGNED: Ravi is now looking after your ticket " + number(id) + ".");
		assertMailed("Ravi");
	}

	@Test
	void aTicketThatMovesToAColleagueIsNewsForThatColleague() {
		long id = assigned();

		assign(admin, id, colleague);

		assertTold("Meera ASSIGNED_TO_YOU: Nila assigned ticket " + number(id) + " to you.",
				"Asha AGENT_ASSIGNED: Meera is now looking after your ticket " + number(id) + ".");
	}

	@Test
	void anAnswerOfAColleagueIsOnlyForTheCustomer() {
		long id = assigned();

		comment(colleague, id, false);

		assertTold("Asha TEAM_REPLIED: Meera replied to your ticket " + number(id) + ".");
	}

	@Test
	void givingATicketBackTellsNobody() {
		long id = assigned();

		tickets.assign(agent.getId(), id, new AssignTicketRequest(null, null));

		assertTold();
	}

	@Test
	void theAssigneeHearsThatTheCustomerReplied() {
		long id = assigned();

		comment(customer, id, false);

		assertTold("Ravi CUSTOMER_REPLIED: Asha replied to ticket " + number(id) + ".");
		assertMailed("Ravi");
	}

	/** The answer also moves the ticket back to IN_PROGRESS. */
	@Test
	void anAnswerToAWaitingTicketIsOneNotification() {
		long id = started();
		move(agent, id, TicketStatus.WAITING_ON_CUSTOMER);
		forget();

		comment(customer, id, false);

		assertTold("Ravi CUSTOMER_REPLIED: Asha replied to ticket " + number(id) + ".");
	}

	@Test
	void theAssigneeHearsThatTheTicketWasReopened() {
		long id = resolved();

		tickets.changeStatus(customer.getId(), id,
				new ChangeStatusRequest(TicketStatus.IN_PROGRESS, "Still broken.", null));

		assertTold("Ravi TICKET_REOPENED: Asha reopened ticket " + number(id) + ".");
		assertMailed("Ravi");
	}

	@Test
	void aColleagueWhoReopensTellsTheAssigneeAndTheCustomer() {
		long id = resolved();

		move(colleague, id, TicketStatus.IN_PROGRESS);

		assertTold("Ravi TICKET_REOPENED: Meera reopened ticket " + number(id) + ".",
				"Asha TICKET_IN_PROGRESS: Meera is working on your ticket " + number(id) + ".");
	}

	@Test
	void nobodyHearsAboutAReplyOnATicketWithoutAnAssignee() {
		long id = create();

		comment(customer, id, false);

		assertTold();
	}

	// --- internal notes ---

	@Test
	void anInternalNoteIsOnlyForTheAssignee() {
		long id = assigned();

		comment(colleague, id, true);

		assertTold("Ravi INTERNAL_NOTE: Meera added an internal note to ticket " + number(id) + ".");
		assertMailed();
	}

	@Test
	void aStatusChangeWithAnInternalNoteTellsTheCustomerOnlyAboutTheStatus() {
		long id = started();

		tickets.changeStatus(colleague.getId(), id,
				new ChangeStatusRequest(TicketStatus.RESOLVED, "He had unplugged it.", true));

		assertTold("Asha TICKET_RESOLVED: Meera resolved your ticket " + number(id) + ".",
				"Ravi INTERNAL_NOTE: Meera added an internal note to ticket " + number(id) + ".");
		assertMailed("Asha");
	}

	/** Their tickets stay assigned to them. */
	@Test
	void anAssigneeWhoIsACustomerNowHearsNothingFromTheTeam() {
		long id = assigned();
		jdbc.update("update users set role = 'CUSTOMER' where id = ?", agent.getId());

		comment(colleague, id, true);

		assertTold();
	}

	// --- deadlines ---

	@Test
	void theAssigneeHearsAboutAMissedDeadlineAndTheCustomerAboutTheHigherPriority() {
		long id = assigned();
		clock.setInstant(START.plus(Duration.ofMinutes(480)));

		breachJob.run();

		assertTold("Ravi DEADLINE_MISSED: Ticket " + number(id) + " has missed its first response deadline.",
				"Asha PRIORITY_RAISED: The priority of your ticket " + number(id) + " was raised to HIGH.");
		assertMailed("Ravi");
	}

	@Test
	void allAdminsHearAboutAMissedDeadlineWhenNobodyHasTheTicket() {
		long id = create();
		clock.setInstant(START.plus(Duration.ofMinutes(480)));

		breachJob.run();

		String missed = " DEADLINE_MISSED: Ticket " + number(id) + " has missed its first response deadline.";
		assertTold("Nila" + missed, "Omar" + missed,
				"Asha PRIORITY_RAISED: The priority of your ticket " + number(id) + " was raised to HIGH.");
		assertMailed("Nila", "Omar");
	}

	@ParameterizedTest
	@ValueSource(strings = { "active = false", "role = 'CUSTOMER'" })
	void anAssigneeWhoCannotHelpAnyMoreCountsAsNobody(String change) {
		assigned();
		jdbc.update("update users set " + change + " where id = ?", agent.getId());
		clock.setInstant(START.plus(Duration.ofMinutes(480)));

		breachJob.run();

		assertThat(told()).filteredOn(line -> line.contains("DEADLINE_MISSED"))
			.extracting(line -> line.split(" ")[0])
			.containsExactlyInAnyOrder("Nila", "Omar");
	}

	@Test
	void twoDeadlinesMissedAtOnceAreOneNotification() {
		long id = assigned();
		clock.setInstant(START.plus(Duration.ofMinutes(4320)));

		breachJob.run();

		assertTold("Ravi DEADLINE_MISSED: Ticket " + number(id)
				+ " has missed its first response deadline and its resolution deadline.",
				"Asha PRIORITY_RAISED: The priority of your ticket " + number(id) + " was raised to URGENT.");
	}

	/** The late answer itself sets the mark. They know that they are late. */
	@Test
	void anAgentIsNotToldAboutTheDeadlineTheirOwnAnswerMissed() {
		long id = assigned();
		clock.setInstant(START.plus(Duration.ofMinutes(480)));

		comment(agent, id, false);

		assertTold("Asha TEAM_REPLIED: Ravi replied to your ticket " + number(id) + ".");
	}

	/** Here the mark, which nobody "did", comes before the change of the status. */
	@Test
	void anAgentIsNotToldAboutTheDeadlineTheirOwnSolutionMissed() {
		long id = started();
		clock.setInstant(START.plus(Duration.ofMinutes(4320)));

		move(agent, id, TicketStatus.RESOLVED);

		assertTold("Asha TICKET_RESOLVED: Ravi resolved your ticket " + number(id) + ".");
	}

	// --- the customer escalates ---

	@Test
	void theAssigneeAndAllAdminsHearThatTheCustomerEscalated() {
		long id = assigned();

		escalate(id);

		String escalated = " CUSTOMER_ESCALATED: Asha escalated ticket " + number(id) + ".";
		assertTold("Ravi" + escalated, "Nila" + escalated, "Omar" + escalated);
		assertMailed("Ravi", "Nila", "Omar");
	}

	@Test
	void anAdminWhoIsAlsoTheAssigneeHearsItOnce() {
		long id = create();
		assign(admin, id, admin);
		forget();

		escalate(id);

		String escalated = " CUSTOMER_ESCALATED: Asha escalated ticket " + number(id) + ".";
		assertTold("Nila" + escalated, "Omar" + escalated);
	}

	// --- nobody else, and nothing else ---

	@Test
	void whatTheCustomerDoesThemselvesIsNoNewsForThem() {
		long id = create();
		tickets.update(customer.getId(), id, new UpdateTicketRequest("Wi-Fi is slow", null, null, null, 0L));
		comment(customer, id, false);
		move(customer, id, TicketStatus.CLOSED);

		assertTold();
	}

	@Test
	void anAgentIsNotToldAboutTheirOwnWork() {
		long id = create();
		move(agent, id, TicketStatus.IN_PROGRESS);
		comment(agent, id, true);
		comment(agent, id, false);
		move(agent, id, TicketStatus.RESOLVED);
		move(agent, id, TicketStatus.IN_PROGRESS);

		assertThat(told()).isNotEmpty().allMatch(line -> line.startsWith("Asha "));
	}

	/** Priority, category and texts have no rule: the customer sees them on the ticket. */
	@Test
	void otherChangesTellNobody() {
		long id = assigned();

		tickets.update(colleague.getId(), id,
				new UpdateTicketRequest(null, null, Priority.URGENT, null, tickets.get(agent.getId(), id).version()));

		assertTold();
	}

	@Test
	void aDisabledCustomerIsNotTold() {
		long id = assigned();
		jdbc.update("update users set active = false where id = ?", customer.getId());

		comment(agent, id, false);

		assertTold();
		assertMailed();
	}

	/** Users choose their own name. A line break in it would end up in the subject of an email. */
	@Test
	void aMessageIsAlwaysOneLine() {
		customer = user("Asha\r\nBcc: everybody@example.com", Role.CUSTOMER);
		long id = assigned();

		comment(customer, id, false);

		assertTold("Ravi CUSTOMER_REPLIED: Asha Bcc: everybody@example.com replied to ticket " + number(id) + ".");
		assertMailed("Ravi");
	}

	// --- after the commit, and never in the way ---

	@Test
	void aChangeThatIsRolledBackTellsNobody() {
		long id = assigned();

		assertThatExceptionOfType(IllegalStateException.class)
			.isThrownBy(() -> transactions.executeWithoutResult(status -> {
				comment(agent, id, false);
				throw new IllegalStateException("Something fails later");
			}));

		assertTold();
		assertMailed();
	}

	/** One transaction for several tickets, as a job could do it. */
	@Test
	void ticketsChangedTogetherAreNotMixedUp() {
		long first = assigned();
		long second = create();

		transactions.executeWithoutResult(status -> {
			comment(agent, first, false);
			move(agent, second, TicketStatus.IN_PROGRESS);
		});

		assertTold("Asha TEAM_REPLIED: Ravi replied to your ticket " + number(first) + ".",
				"Asha TICKET_IN_PROGRESS: Ravi is working on your ticket " + number(second) + ".");
	}

	@Test
	void aNotificationThatCannotBeSavedDoesNotUndoTheChange() {
		long id = started();
		jdbc.execute("alter table notifications add constraint broken_on_purpose check (ticket_id <> " + id + ")");

		move(agent, id, TicketStatus.RESOLVED);

		assertTold();
		assertThat(tickets.get(customer.getId(), id).status()).isEqualTo(TicketStatus.RESOLVED);
		long other = create();
		comment(agent, other, false);
		assertTold("Asha TEAM_REPLIED: Ravi replied to your ticket " + number(other) + ".");
	}

	@Test
	@Timeout(30)
	void aChangeDoesNotWaitForItsNotifications() {
		long id = started();
		CountDownLatch release = block(notificationExecutor);
		try {
			move(agent, id, TicketStatus.RESOLVED);

			assertThat(stored()).isEmpty();
		}
		finally {
			release.countDown();
		}
		assertThat(told()).hasSize(1);
	}

	@Test
	@Timeout(60)
	void aFullQueueLosesTheNotificationButNotTheChange(CapturedOutput log) {
		long id = started();
		CountDownLatch release = block(notificationExecutor);
		try {
			assertThatExceptionOfType(TaskRejectedException.class).isThrownBy(() -> {
				while (true) {
					notificationExecutor.execute(() -> {
					});
				}
			});

			move(agent, id, TicketStatus.RESOLVED);
		}
		finally {
			release.countDown();
		}
		assertThat(log).contains("Nobody was notified about TicketAction[ticketId=" + id);
		Awaitility.await().until(() -> notificationExecutor.getQueueSize() == 0);
		assertTold();
		assertThat(tickets.get(customer.getId(), id).status()).isEqualTo(TicketStatus.RESOLVED);
	}

	@Test
	void theSameEventAgainTellsNobodyASecondTime(@Autowired Actions actions,
			@Autowired ApplicationEventPublisher events) {
		long id = assigned();
		actions.published.clear();
		comment(agent, id, false);
		assertTold("Asha TEAM_REPLIED: Ravi replied to your ticket " + number(id) + ".");
		jdbc.update("update notifications set read_at = now()");
		clock.advance(Duration.ofMinutes(1));

		transactions.executeWithoutResult(status -> events.publishEvent(actions.published.getFirst()));

		assertThat(told()).hasSize(1);
		assertMailed("Asha");
	}

	// --- emails ---

	@Test
	void anEmailHasTheMessageTheTitleAndALinkButNothingFromTheConversation() throws Exception {
		long id = assigned();

		comment(agent, id, false);

		assertMailed("Asha");
		assertThat(mails.sent().getFirst().getSubject()).isEqualTo("Ravi replied to your ticket " + number(id) + ".");
		ByteArrayOutputStream raw = new ByteArrayOutputStream();
		mails.sent().getFirst().writeTo(raw);
		assertThat(raw.toString(StandardCharsets.UTF_8))
			.contains("Ticket: Wi-Fi is down", "https://help.example.com/tickets/" + id)
			.doesNotContain("A secret text.");
	}

	@Test
	void anEmailIsTriedAgainWhenTheMailServerFails() {
		long id = started();
		mails.failNext(2);

		move(agent, id, TicketStatus.RESOLVED);

		assertMailed("Asha");
		assertThat(mails.attempts()).isEqualTo(3);
	}

	@Test
	void aMailServerThatStaysDownLosesTheEmailButNothingElse() {
		long id = started();
		mails.failNext(3);

		move(agent, id, TicketStatus.RESOLVED);

		assertTold("Asha TICKET_RESOLVED: Ravi resolved your ticket " + number(id) + ".");
		assertMailed();
		assertThat(mails.attempts()).isEqualTo(3);
		assertThat(tickets.get(customer.getId(), id).status()).isEqualTo(TicketStatus.RESOLVED);
		comment(agent, id, false);
		assertMailed("Asha");
	}

	/** Emails have a thread of their own. */
	@Test
	@Timeout(30)
	void aSlowMailServerDoesNotHoldUpTheNotificationsInTheApp() {
		long id = started();
		CountDownLatch release = block(mailExecutor);
		try {
			move(agent, id, TicketStatus.RESOLVED);
			waitUntilIdle(notificationExecutor);

			assertThat(stored()).hasSize(1);
		}
		finally {
			release.countDown();
		}
		assertMailed("Asha");
	}

	// --- helpers ---

	private User user(String name, Role role) {
		return users.save(new User(UUID.randomUUID() + "@example.com", "not-a-real-hash", name, role));
	}

	private long create() {
		long id = tickets
			.create(customer.getId(), new CreateTicketRequest("Wi-Fi is down", "No network since morning.", null, null,
					null))
			.id();
		forget();
		return id;
	}

	/** To Ravi, and not started yet. */
	private long assigned() {
		long id = create();
		assign(agent, id, agent);
		forget();
		return id;
	}

	private long started() {
		long id = create();
		move(agent, id, TicketStatus.IN_PROGRESS);
		forget();
		return id;
	}

	private long resolved() {
		long id = started();
		move(agent, id, TicketStatus.RESOLVED);
		forget();
		return id;
	}

	/** Steps a moment, as between two real requests. The same moment would be the same fact. */
	private void move(User actor, long id, TicketStatus to) {
		clock.advance(Duration.ofMillis(1));
		tickets.changeStatus(actor.getId(), id, new ChangeStatusRequest(to, null, null));
	}

	private void comment(User author, long id, boolean internal) {
		clock.advance(Duration.ofMillis(1));
		comments.create(author.getId(), id, new CreateCommentRequest("A secret text.", internal));
	}

	private void assign(User actor, long id, User assignee) {
		tickets.assign(actor.getId(), id, new AssignTicketRequest(assignee.getId(), null));
	}

	private void escalate(long id) {
		tickets.escalate(customer.getId(), id, new EscalateTicketRequest("The exam is tomorrow."));
	}

	private String number(long id) {
		return "HD-" + id;
	}

	/** Starts from nothing: what was sent until now is not part of the test. */
	private void forget() {
		waitForNotifications();
		jdbc.update("delete from notifications");
		mails.reset();
	}

	/** Everything everybody was told since the last {@link #forget}, in any order. */
	private void assertTold(String... expected) {
		assertThat(told()).containsExactlyInAnyOrder(expected);
	}

	private List<String> told() {
		waitForNotifications();
		return stored();
	}

	private List<String> stored() {
		return jdbc.queryForList("select split_part(replace(u.full_name, e'\r', ' '), ' ', 1) || ' ' || n.type || ': ' "
				+ "|| n.message from notifications n join users u on u.id = n.user_id order by n.id", String.class);
	}

	/** Who got an email since the last {@link #forget}, in any order. */
	private void assertMailed(String... names) {
		waitForNotifications();
		List<String> expected = new ArrayList<>();
		for (User user : List.of(customer, agent, colleague, admin, otherAdmin)) {
			if (List.of(names).contains(user.getFullName())) {
				expected.add(user.getEmail());
			}
		}
		assertThat(expected).hasSameSizeAs(names);
		assertThat(mails.sent()).extracting(TicketNotificationTest::recipient)
			.containsExactlyInAnyOrderElementsOf(expected);
	}

	private static String recipient(Message mail) {
		try {
			assertThat(mail.getAllRecipients()).hasSize(1);
			return mail.getAllRecipients()[0].toString();
		}
		catch (MessagingException ex) {
			throw new IllegalStateException(ex);
		}
	}

	private void waitForNotifications() {
		waitUntilIdle(notificationExecutor);
		waitUntilIdle(mailExecutor);
	}

	/** Both executors have one thread, so when this task has run, all earlier ones have too. */
	private static void waitUntilIdle(ThreadPoolTaskExecutor executor) {
		try {
			executor.submit(() -> {
			}).get(30, TimeUnit.SECONDS);
		}
		catch (Exception ex) {
			throw new IllegalStateException("The executor is still busy", ex);
		}
	}

	private static CountDownLatch block(ThreadPoolTaskExecutor executor) {
		CountDownLatch started = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		executor.execute(() -> {
			started.countDown();
			try {
				release.await(60, TimeUnit.SECONDS);
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
			}
		});
		try {
			started.await();
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		}
		return release;
	}

}
