package io.github.viveksadhu9725.helpdesk.ticket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.viveksadhu9725.helpdesk.IntegrationTest;
import io.github.viveksadhu9725.helpdesk.TestUsers;
import io.github.viveksadhu9725.helpdesk.sla.Priority;
import io.github.viveksadhu9725.helpdesk.user.Role;
import io.github.viveksadhu9725.helpdesk.user.User;
import javax.sql.DataSource;

/**
 * Reading the AI's suggestion and deciding about it, against a real database.
 *
 * <p>The AI is switched off in the test profile, which is deliberate here: the suggestions are written
 * straight into the table, so these tests are about the three endpoints and nothing else - no stub
 * service, no background thread, nothing to wait for. What puts a suggestion there is
 * {@code TicketClassificationFlowTest}'s subject.
 */
@IntegrationTest
class TicketClassificationApiTest {

	private static final String SUGGESTION = "/ai/classification";

	@Autowired
	private MockMvcTester mvc;

	@Autowired
	private TestUsers testUsers;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private TicketClassificationService classification;

	@Autowired
	private DataSource dataSource;

	@Autowired
	private TransactionTemplate transactions;

	@Autowired
	private TicketRepository tickets;

	private User customer;

	private User agent;

	private String agentToken;

	private long ticketId;

	private long billing;

	private long technical;

	@BeforeEach
	void anOpenTicketWithNoSuggestionYet() {
		customer = testUsers.create(Role.CUSTOMER);
		agent = testUsers.create(Role.AGENT);
		agentToken = testUsers.bearer(agent);
		ticketId = insertTicket(Map.of());
		billing = categoryId("Billing / Fees");
		technical = categoryId("Technical");
	}

	@AfterEach
	void leaveTheSeededCategoriesAsTheyWere() {
		// One test switches a category off, and the seeded categories are shared by every test in this
		// context: a category left inactive breaks whichever class happens to run next.
		jdbc.update("update categories set active = true where id = ?", technical);
	}

	// --- reading ---

	@Test
	void aTicketNobodyHasAskedTheAiAboutIsAnAnswerAndNotAMissingThing() {
		// NONE is what every ticket looks like on a deployment running without an AI service, so a 404
		// here would mean the whole feature reads as broken rather than as switched off.
		MvcTestResult answer = get(agentToken);

		assertThat(answer).hasStatusOk().bodyJson().extractingPath("$.status").isEqualTo("NONE");
		for (String field : List.of("suggestedCategory", "suggestedPriority", "confidence", "classifiedAt")) {
			assertThat(answer).bodyJson().extractingPath("$." + field).as(field).isNull();
		}
	}

	@Test
	void aSuggestionIsReadWithItsCategoryPriorityAndConfidence() {
		suggest(billing, Priority.HIGH, "0.880");

		MvcTestResult answer = get(agentToken);

		assertThat(answer).hasStatusOk().bodyJson().extractingPath("$.status").isEqualTo("SUGGESTED");
		assertThat(answer).bodyJson().extractingPath("$.ticketId").isEqualTo((int) ticketId);
		assertThat(answer).bodyJson().extractingPath("$.suggestedPriority").isEqualTo("HIGH");
		assertThat(answer).bodyJson().extractingPath("$.confidence").isEqualTo(0.880);
		assertThat(answer).bodyJson()
			.extractingPath("$.suggestedCategory")
			.isEqualTo(Map.of("id", (int) billing, "name", "Billing / Fees", "active", true));
	}

	@Test
	void adminsReadItToo() {
		suggest(billing, Priority.HIGH, "0.880");

		assertThat(get(testUsers.bearer(Role.ADMIN))).hasStatusOk();
	}

	// --- accepting ---

	@Test
	void acceptingPutsTheSuggestedCategoryAndPriorityOnTheTicket() {
		suggest(billing, Priority.URGENT, "0.910");

		assertThat(post(agentToken, "/accept")).hasStatusOk()
			.bodyJson()
			.extractingPath("$.status")
			.isEqualTo("ACCEPTED");

		assertThat(column("category_id")).isEqualTo(billing);
		assertThat(column("priority")).isEqualTo("URGENT");
		// The suggestion itself is kept beside it, so the ticket still says what was suggested.
		assertThat(column("ai_suggested_category_id")).isEqualTo(billing);
		assertThat(column("ai_suggestion_status")).isEqualTo("ACCEPTED");
	}

	@Test
	void acceptingWritesTheAgentIntoTheHistoryForEveryChangeItMade() {
		suggest(billing, Priority.URGENT, "0.910");

		post(agentToken, "/accept");

		// Three entries, not one: somebody reading the history should see that the category and the
		// priority changed, as themselves, and who stands behind them.
		assertThat(events()).containsExactlyInAnyOrder(
				Map.of("type", "AI_SUGGESTION_ACCEPTED", "actor_id", agent.getId()),
				Map.of("type", "CATEGORY_CHANGED", "actor_id", agent.getId()),
				Map.of("type", "PRIORITY_CHANGED", "actor_id", agent.getId()));
	}

	@Test
	void acceptingANewPriorityAlsoMovesTheDeadlines() {
		suggest(billing, Priority.URGENT, "0.910");
		Object firstResponseDue = column("first_response_due_at");

		post(agentToken, "/accept");

		// URGENT is 30 minutes to a first answer against MEDIUM's 480, counted from creation.
		assertThat(column("first_response_due_at")).isNotEqualTo(firstResponseDue);
	}

	@Test
	void acceptingASuggestionWithNoCategoryStillSettlesThePriorityAndTheQuestion() {
		// "None of these fits" is a real answer, and an agent can agree with it.
		suggest(null, Priority.LOW, "0.400");

		assertThat(post(agentToken, "/accept")).hasStatusOk();

		assertThat(column("category_id")).isNull();
		assertThat(column("priority")).isEqualTo("LOW");
		assertThat(column("ai_suggestion_status")).isEqualTo("ACCEPTED");
		// No CATEGORY_CHANGED, because there was no category to change; the priority did change.
		assertThat(events()).containsExactlyInAnyOrder(
				Map.of("type", "AI_SUGGESTION_ACCEPTED", "actor_id", agent.getId()),
				Map.of("type", "PRIORITY_CHANGED", "actor_id", agent.getId()));
	}

	@Test
	void acceptingASuggestionWhoseCategoryWasSwitchedOffSinceIsRefusedWithAReason() {
		suggest(technical, Priority.HIGH, "0.900");
		jdbc.update("update categories set active = false where id = ?", technical);

		assertThat(post(agentToken, "/accept")).hasStatus(409)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("CONFLICT");

		assertThat(column("category_id")).isNull();
		assertThat(column("ai_suggestion_status")).as("the suggestion is left as it was").isEqualTo("SUGGESTED");
	}

	@ParameterizedTest
	@EnumSource(value = AiSuggestionStatus.class, names = "SUGGESTED", mode = EnumSource.Mode.EXCLUDE)
	void thereIsNothingToAcceptOrRejectUnlessASuggestionIsWaiting(AiSuggestionStatus status) {
		suggest(billing, Priority.HIGH, "0.900");
		jdbc.update("update tickets set ai_suggestion_status = ? where id = ?", status.name(), ticketId);

		for (String decision : List.of("/accept", "/reject")) {
			assertThat(post(agentToken, decision)).as(status + decision)
				.hasStatus(409)
				.bodyJson()
				.extractingPath("$.code")
				.isEqualTo("CONFLICT");
		}
	}

	@Test
	void aClosedTicketIsFinishedAndItsCategoryIsNotRewrittenAfterwards() {
		suggest(billing, Priority.HIGH, "0.900");
		jdbc.update("update tickets set status = 'CLOSED', closed_at = now() where id = ?", ticketId);

		assertThat(post(agentToken, "/accept")).hasStatus(409);
		assertThat(post(agentToken, "/reject")).hasStatus(409);
	}

	// --- rejecting ---

	@Test
	void rejectingChangesNothingAboutTheTicketAndKeepsWhatWasSuggested() {
		suggest(billing, Priority.URGENT, "0.910");

		assertThat(post(agentToken, "/reject")).hasStatusOk()
			.bodyJson()
			.extractingPath("$.suggestedCategory.id")
			.isEqualTo((int) billing);

		assertThat(column("category_id")).isNull();
		assertThat(column("priority")).isEqualTo("MEDIUM");
		assertThat(column("ai_suggested_category_id")).as("kept, so the ticket can show what was turned down")
			.isEqualTo(billing);
		assertThat(column("ai_suggestion_status")).isEqualTo("REJECTED");
		// Nothing happened to the ticket, so there is nothing to put in its history.
		assertThat(events()).isEmpty();
	}

	// --- who may do any of it ---

	@ParameterizedTest
	@ValueSource(strings = { "", "/accept", "/reject" })
	void theCustomerIsRefusedEvenOnTheirOwnTicket(String path) {
		suggest(billing, Priority.HIGH, "0.900");

		assertThat(send(testUsers.bearer(customer), path)).hasStatus(403)
			.bodyJson()
			.extractingPath("$.code")
			.isEqualTo("FORBIDDEN");
	}

	@ParameterizedTest
	@ValueSource(strings = { "", "/accept", "/reject" })
	void aCustomerLearnsNothingAboutSomebodyElsesTicket(String path) {
		String stranger = testUsers.bearer(Role.CUSTOMER);

		// The same answer as for a ticket that does not exist, so the endpoint cannot be used to find
		// out which ids are real.
		assertThat(send(stranger, path)).hasStatus(404);
	}

	@ParameterizedTest
	@ValueSource(strings = { "", "/accept", "/reject" })
	void anUnknownTicketIsNotFound(String path) {
		ticketId = 9_999_999L;

		assertThat(send(agentToken, path)).hasStatus(404);
	}

	@ParameterizedTest
	@ValueSource(strings = { "", "/accept", "/reject" })
	void withoutATokenNothingIsAnswered(String path) {
		assertThat(mvc.get().uri(url() + path)).hasStatus(401);
	}

	// --- what is not worth asking about ---

	@Test
	void aTicketThatWasDeletedBeforeTheThreadRanIsNotAskedAbout() {
		// The background thread holds an id, not a ticket, and between the two anything can happen.
		assertThat(classification.startClassifying(9_999_999L)).isEmpty();
	}

	@ParameterizedTest
	@ValueSource(strings = { "RESOLVED", "CLOSED" })
	void aTicketThatIsAlreadyFinishedIsNotAskedAbout(String status) {
		// Somebody answered it within the second it took to get here. A suggested category on a ticket
		// that is already resolved helps nobody, and auto-apply would be changing a finished ticket.
		jdbc.update("update tickets set status = ?, resolved_at = now() where id = ?", status, ticketId);

		assertThat(classification.startClassifying(ticketId)).isEmpty();
		assertThat(column("ai_suggestion_status")).isEqualTo("NONE");
	}

	@ParameterizedTest
	@EnumSource(value = AiSuggestionStatus.class, names = "NONE", mode = EnumSource.Mode.EXCLUDE)
	void aTicketIsOnlyEverClassifiedOnce(AiSuggestionStatus status) {
		// The second brake against a loop, under the listener's own: whatever else publishes a change
		// to this ticket, and however often, only a ticket nobody has asked about yet is asked about.
		jdbc.update("update tickets set ai_suggestion_status = ? where id = ?", status.name(), ticketId);

		assertThat(classification.startClassifying(ticketId)).isEmpty();
	}

	@Test
	void aTicketNobodyHasAskedAboutYetIsMarkedAsBeingClassifiedAndItsTextHandedOver() {
		assertThat(classification.startClassifying(ticketId))
			.get()
			.extracting(TicketClassificationService.TicketText::title)
			.isEqualTo("Wi-Fi is down");

		assertThat(column("ai_suggestion_status")).isEqualTo("PENDING");
	}

	// --- the version ---

	@Test
	void aSuggestionArrivingDoesNotMakeAnAgentsOwnEditFail() {
		// The agent read the ticket at version 0 and is about to change it. If the AI's suggestion
		// raised the version in between, their edit would come back as "somebody changed this" - a
		// robot having an opinion is not somebody changing the ticket.
		long before = (long) column("version");
		jdbc.update("update tickets set ai_suggestion_status = 'PENDING' where id = ?", ticketId);

		classification.store(ticketId, billing, Priority.HIGH, new BigDecimal("0.880"));

		assertThat(column("ai_suggestion_status")).isEqualTo("SUGGESTED");
		assertThat(column("version")).as("a suggestion is not a change to the ticket").isEqualTo(before);
	}

	@Test
	void acceptingASuggestionDoesRaiseTheVersion() {
		// Because it changes the category and the priority, which are the ticket itself.
		suggest(billing, Priority.URGENT, "0.910");
		long before = (long) column("version");

		post(agentToken, "/accept");

		assertThat(column("version")).isEqualTo(before + 1);
	}

	@Test
	void aSuggestionWrittenOnTopOfSomebodyElsesChangeIsRefusedByTheDatabase() {
		// The other half of the claim above, and what the whole dropping-a-suggestion story rests on:
		// excluding the fields from locking must not stop the version being CHECKED. Hibernate writes
		// every column of the row, so without the check this write would put the priority it read back
		// over the one the agent had just set - a lost update, in silence.
		jdbc.update("update tickets set ai_suggestion_status = 'PENDING' where id = ?", ticketId);

		assertThatExceptionOfType(OptimisticLockingFailureException.class)
			.isThrownBy(() -> transactions.executeWithoutResult(status -> {
				Ticket ticket = tickets.findById(ticketId).orElseThrow();
				anAgentChangesTheTicketMeanwhile();
				ticket.suggestClassification(null, Priority.LOW, new BigDecimal("0.100"), Instant.now());
				tickets.saveAndFlush(ticket);
			}));

		// The agent's change stands, and no suggestion was written over it.
		assertThat(column("priority")).isEqualTo("URGENT");
		assertThat(column("ai_suggestion_status")).isEqualTo("PENDING");
	}

	/**
	 * On a connection of its own, because a {@code JdbcTemplate} inside a transaction uses that
	 * transaction's connection and would be the same change rather than a competing one.
	 */
	private void anAgentChangesTheTicketMeanwhile() {
		try (Connection connection = dataSource.getConnection();
				PreparedStatement statement = connection
					.prepareStatement("update tickets set priority = 'URGENT', version = version + 1 where id = ?")) {
			statement.setLong(1, ticketId);
			statement.executeUpdate();
		}
		catch (SQLException ex) {
			throw new IllegalStateException(ex);
		}
	}

	// --- helpers ---

	private String url() {
		return "/api/v1/tickets/" + ticketId + SUGGESTION;
	}

	private MvcTestResult get(String token) {
		return mvc.get().uri(url()).header(HttpHeaders.AUTHORIZATION, token).exchange();
	}

	private MvcTestResult post(String token, String decision) {
		return mvc.post().uri(url() + decision).header(HttpHeaders.AUTHORIZATION, token).exchange();
	}

	/** @param path empty for the GET, {@code /accept} or {@code /reject} for the two POSTs */
	private MvcTestResult send(String token, String path) {
		return mvc.perform(mvc.method(path.isEmpty() ? HttpMethod.GET : HttpMethod.POST)
			.uri(url() + path)
			.header(HttpHeaders.AUTHORIZATION, token));
	}

	/** Writes a suggestion straight into the table, as the background thread would have done. */
	private void suggest(Long categoryId, Priority priority, String confidence) {
		jdbc.update("""
				update tickets set ai_suggested_category_id = ?, ai_suggested_priority = ?, ai_confidence = ?,
				ai_classified_at = now(), ai_suggestion_status = 'SUGGESTED' where id = ?""",
				categoryId, priority.name(), new BigDecimal(confidence), ticketId);
	}

	private Object column(String name) {
		return jdbc.queryForObject("select " + name + " from tickets where id = ?", Object.class, ticketId);
	}

	private List<Map<String, Object>> events() {
		return jdbc.queryForList("select type, actor_id from ticket_events where ticket_id = ? order by id", ticketId);
	}

	private long insertTicket(Map<String, ?> columns) {
		return new TicketRows(jdbc).insert(customer.getId(), columns);
	}

	private long categoryId(String name) {
		return jdbc.queryForObject("select id from categories where name = ?", Long.class, name);
	}

}
