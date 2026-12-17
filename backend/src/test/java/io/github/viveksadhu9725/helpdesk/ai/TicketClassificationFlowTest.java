package io.github.viveksadhu9725.helpdesk.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

import io.github.viveksadhu9725.helpdesk.TestUsers;
import io.github.viveksadhu9725.helpdesk.TestcontainersConfiguration;
import io.github.viveksadhu9725.helpdesk.common.correlation.CorrelationId;
import io.github.viveksadhu9725.helpdesk.settings.SettingKey;
import io.github.viveksadhu9725.helpdesk.user.Role;
import io.github.viveksadhu9725.helpdesk.user.User;

/**
 * A ticket is created and, with nobody asking for it, comes back with a suggestion - against a real
 * database and a real HTTP call to something standing in for the AI service.
 *
 * <p>This is the only test with the AI switched on, so it pays for a context and a database container
 * of its own. Everything that does not need a running AI service is tested without one.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import({ TestcontainersConfiguration.class, TestUsers.class })
class TicketClassificationFlowTest {

	private static final String TOKEN = "a-secret-for-this-test-only";

	/** Started before the context, because the context needs its address. */
	private static final StubAiService AI_SERVICE = new StubAiService();

	static {
		AI_SERVICE.start();
	}

	/** How long to wait for work that happens on another thread. Generous: it is only ever reached. */
	private static final Duration SOON = Duration.ofSeconds(15);

	@DynamicPropertySource
	static void pointTheBackendAtTheStub(DynamicPropertyRegistry registry) {
		registry.add("helpdesk.ai.enabled", () -> true);
		registry.add("helpdesk.ai.service-url", AI_SERVICE::baseUrl);
		registry.add("helpdesk.ai.internal-token", () -> TOKEN);
	}

	@AfterAll
	static void stopTheStub() {
		AI_SERVICE.stop();
	}

	@Autowired
	private MockMvcTester mvc;

	@Autowired
	private TestUsers testUsers;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private TicketClassifier classifier;

	private User customer;

	private String customerToken;

	private long billing;

	@BeforeEach
	void aCustomerAndAnAiServiceThatAnswers() {
		customer = testUsers.create(Role.CUSTOMER);
		customerToken = testUsers.bearer(customer);
		billing = categoryId("Billing / Fees");
		// Every test starts from the default: the system applies nothing by itself.
		jdbc.update("delete from app_settings");
		AI_SERVICE.answerWith(suggestion(billing, "HIGH", 0.91));
	}

	@Test
	void theClassifierReallyRunsOnTheAiPoolAndNotOnTheRequestThread() {
		// @Async only does anything while something in the context switches it on, and the one
		// @EnableAsync lives in the notification package - a feature this one has nothing to do with.
		// Were it ever moved or removed, classification would quietly become part of creating a
		// ticket: the customer would wait 25 seconds for a model, and every test here would still
		// pass. A proxy around this bean is what @Async leaves behind, and it is the cheapest proof
		// that the annotation is doing something.
		assertThat(AopUtils.isAopProxy(classifier)).as("TicketClassifier is not proxied, so @Async does nothing")
			.isTrue();
	}

	// --- the ordinary round ---

	@Test
	void aNewTicketComesBackWithASuggestionWithoutAnybodyAskingForOne() {
		long ticketId = createTicket(null);

		awaitStatus(ticketId, "SUGGESTED");

		assertThat(column(ticketId, "ai_suggested_category_id")).isEqualTo(billing);
		assertThat(column(ticketId, "ai_suggested_priority")).isEqualTo("HIGH");
		assertThat(column(ticketId, "ai_confidence")).hasToString("0.910");
		assertThat(column(ticketId, "ai_classified_at")).isNotNull();
		// Nothing about the ticket itself changed: a suggestion is not a decision.
		assertThat(column(ticketId, "category_id")).isNull();
		assertThat(column(ticketId, "priority")).isEqualTo("MEDIUM");
		// One history entry, by nobody, because nobody did it.
		assertThat(events(ticketId)).containsExactly(
				Map.of("type", "CREATED", "actor_id", customer.getId()),
				Map.of("type", "AI_CLASSIFIED"));
	}

	@Test
	void theTicketSaysItIsBeingClassifiedBeforeTheCallEvenGoesOut() throws Exception {
		// The point of this being a transaction of its own. While the call is held below, the backend
		// is blocked inside it, so what another connection can see is exactly what was committed
		// first - and that has to be PENDING. Without it, a crash in the middle of a call would leave
		// NONE behind and nobody could tell "never asked" from "asked, and something died".
		AI_SERVICE.holdTheNextCall();

		long ticketId = createTicket(null);
		AI_SERVICE.awaitACall();

		assertThat(column(ticketId, "ai_suggestion_status")).isEqualTo("PENDING");

		AI_SERVICE.letItAnswer();
		awaitStatus(ticketId, "SUGGESTED");
	}

	@Test
	void theAiServiceIsSentTheTicketTheActiveCategoriesAndTheSharedSecret() throws Exception {
		createTicket(null);
		AI_SERVICE.awaitACall();

		String sent = AI_SERVICE.requests().getFirst();
		assertThat(sent).contains("Charged twice for this term's fees").contains("left my account twice");
		assertThat(sent).contains("Billing / Fees").contains("Technical");
		assertThat(AI_SERVICE.tokens()).containsExactly(TOKEN);
	}

	@Test
	void oneCorrelationIdTiesTheRequestAndTheAiServiceTogether() throws Exception {
		// The payoff of carrying the MDC onto the AI pool: the agent who created the ticket, the
		// backend's own log lines for the classification, and the AI service's log lines for it can
		// all be found with the same one word.
		String id = "a-correlation-id-of-my-own";

		MvcTestResult created = mvc.post()
			.uri("/api/v1/tickets")
			.header(HttpHeaders.AUTHORIZATION, customerToken)
			.header(CorrelationId.HEADER, id)
			.contentType(MediaType.APPLICATION_JSON)
			.content(ticketJson(null))
			.exchange();
		AI_SERVICE.awaitACall();

		assertThat(created.getResponse().getHeader(CorrelationId.HEADER)).isEqualTo(id);
		assertThat(AI_SERVICE.correlationIds()).containsExactly(id);
	}

	@Test
	void anAiServiceWithAProblemLeavesTheTicketMarkedFailedAndNothingElse() {
		AI_SERVICE.failEveryCall();

		long ticketId = createTicket(null);

		awaitStatus(ticketId, "FAILED");
		assertThat(column(ticketId, "ai_suggested_category_id")).isNull();
		assertThat(column(ticketId, "priority")).isEqualTo("MEDIUM");
		// No AI_CLASSIFIED: nothing was classified. An outage is not part of a ticket's story.
		assertThat(events(ticketId)).containsExactly(Map.of("type", "CREATED", "actor_id", customer.getId()));
	}

	@Test
	void anAnswerThatBreaksTheRulesIsTreatedAsNoAnswerAtAll() {
		// A confidence of "very" is not something to store, and not something to guess around either.
		AI_SERVICE.answerWith("{\"categoryId\":null,\"priority\":\"HIGH\",\"confidence\":\"very\"}");

		long ticketId = createTicket(null);

		awaitStatus(ticketId, "FAILED");
	}

	// --- applying it without anybody looking ---

	@Test
	void withTheSettingOnAConfidentSuggestionIsPutOnTheTicketBySystem() {
		autoApply(true);

		long ticketId = createTicket(null);

		awaitStatus(ticketId, "ACCEPTED");
		assertThat(column(ticketId, "category_id")).isEqualTo(billing);
		assertThat(column(ticketId, "priority")).isEqualTo("HIGH");
		// Null actor throughout: the audit log says the system did it, and does not blame an agent for
		// a decision they never made. No AI_SUGGESTION_ACCEPTED either - nobody agreed with anything,
		// a setting was switched on, and the acceptance rate must not count that as agreement.
		assertThat(events(ticketId)).containsExactly(
				Map.of("type", "CREATED", "actor_id", customer.getId()),
				Map.of("type", "AI_CLASSIFIED"),
				Map.of("type", "CATEGORY_CHANGED"),
				Map.of("type", "PRIORITY_CHANGED"));
	}

	@Test
	void applyingASuggestionDoesNotStartAnotherRoundOfClassifying() {
		// Applying it changes the ticket, and a changed ticket announces itself exactly as any other
		// does. If that reached the classifier again, every confident suggestion would classify the
		// ticket twice, and twice again, for as long as the quota lasted.
		autoApply(true);

		long ticketId = createTicket(null);

		awaitStatus(ticketId, "ACCEPTED");
		// Give a second round the time it would need to show up.
		await().during(Duration.ofMillis(500)).atMost(SOON).until(() -> AI_SERVICE.calls() == 1);
	}

	@Test
	void nothingIsAppliedWhileTheSettingIsOff() {
		autoApply(false);

		long ticketId = createTicket(null);

		awaitStatus(ticketId, "SUGGESTED");
		assertThat(column(ticketId, "category_id")).isNull();
	}

	@Test
	void nothingIsAppliedWhenTheCustomerChoseACategoryThemselves() {
		// Their own choice is not overruled by a machine, however sure the machine is.
		autoApply(true);
		long technical = categoryId("Technical");

		long ticketId = createTicket(technical);

		awaitStatus(ticketId, "SUGGESTED");
		assertThat(column(ticketId, "category_id")).isEqualTo(technical);
		assertThat(column(ticketId, "priority")).isEqualTo("MEDIUM");
	}

	@Test
	void nothingIsAppliedWhenTheAiIsNotQuiteSureEnough() {
		// 0.84 against a threshold of 0.85: the one that has to be checked, because an off-by-one here
		// would apply suggestions nobody meant to be applied.
		autoApply(true);
		AI_SERVICE.answerWith(suggestion(billing, "HIGH", 0.84));

		long ticketId = createTicket(null);

		awaitStatus(ticketId, "SUGGESTED");
		assertThat(column(ticketId, "category_id")).isNull();
	}

	@Test
	void exactlyTheThresholdIsSureEnough() {
		autoApply(true);
		AI_SERVICE.answerWith(suggestion(billing, "HIGH", 0.85));

		long ticketId = createTicket(null);

		awaitStatus(ticketId, "ACCEPTED");
	}

	// --- helpers ---

	/** Changes the setting the way an admin would, but without the endpoint in the way. */
	private void autoApply(boolean on) {
		jdbc.update("insert into app_settings (key, value, updated_at, updated_by) values (?, ?, ?, ?)",
				SettingKey.AUTO_APPLY_CLASSIFICATION.key(), String.valueOf(on),
				Timestamp.from(Instant.now()), testUsers.create(Role.ADMIN).getId());
	}

	private static String suggestion(Long categoryId, String priority, double confidence) {
		return """
				{"categoryId":%s,"priority":"%s","confidence":%s,"reasoning":"The fee was taken twice."}"""
			.formatted(categoryId, priority, confidence);
	}

	private String ticketJson(Long categoryId) {
		return """
				{"title":"Charged twice for this term's fees",
				 "description":"The fee for this term left my account twice on Monday. Please refund one."
				 %s}""".formatted(categoryId == null ? "" : ", \"categoryId\": " + categoryId);
	}

	private long createTicket(Long categoryId) {
		MvcTestResult created = mvc.post()
			.uri("/api/v1/tickets")
			.header(HttpHeaders.AUTHORIZATION, customerToken)
			.contentType(MediaType.APPLICATION_JSON)
			.content(ticketJson(categoryId))
			.exchange();
		assertThat(created).hasStatus(201);
		return jdbc.queryForObject("select id from tickets where customer_id = ? order by id desc limit 1", Long.class,
				customer.getId());
	}

	/** Waits for the background thread to have written its answer. */
	private void awaitStatus(long ticketId, String status) {
		await().atMost(SOON)
			.pollInterval(Duration.ofMillis(50))
			.untilAsserted(() -> assertThat(column(ticketId, "ai_suggestion_status")).isEqualTo(status));
	}

	private Object column(long ticketId, String name) {
		return jdbc.queryForObject("select " + name + " from tickets where id = ?", Object.class, ticketId);
	}

	private List<Map<String, Object>> events(long ticketId) {
		return jdbc
			.queryForList("select type, actor_id from ticket_events where ticket_id = ? order by id", ticketId)
			.stream()
			.map(row -> row.get("actor_id") == null ? Map.of("type", row.get("type"))
					: Map.of("type", row.get("type"), "actor_id", row.get("actor_id")))
			.toList();
	}

	private long categoryId(String name) {
		return jdbc.queryForObject("select id from categories where name = ?", Long.class, name);
	}

}
