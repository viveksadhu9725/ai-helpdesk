package io.github.viveksadhu9725.helpdesk.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Limit;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;

import io.github.viveksadhu9725.helpdesk.TestcontainersConfiguration;
import io.github.viveksadhu9725.helpdesk.demo.DemoDataSeeder.Outcome;
import io.github.viveksadhu9725.helpdesk.report.dto.ReportSummaryResponse;
import io.github.viveksadhu9725.helpdesk.sla.SlaPolicyService;
import io.github.viveksadhu9725.helpdesk.ticket.TicketRepository;
import tools.jackson.databind.json.JsonMapper;

/**
 * The application as it starts with the demo profile on an empty database of its own. Tests that change
 * something are rolled back, so each one finds what the start has left.
 */
@SpringBootTest(properties = { "helpdesk.admin.email=owner@example.com", "helpdesk.admin.password=Real-owner-1",
		"helpdesk.demo.admin-password=Test-admin-1", "helpdesk.demo.agent-password=Test-agent-1",
		"helpdesk.demo.customer-password=Test-customer-1" })
@AutoConfigureMockMvc
@ActiveProfiles({ "test", "demo" })
@Import(TestcontainersConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class DemoDataSeederTest {

	@Autowired
	private DemoDataSeeder seeder;

	@Autowired
	private DemoKnowledgeBaseSeeder knowledgeBaseSeeder;

	@Autowired
	private JdbcClient jdbc;

	@Autowired
	private TicketRepository tickets;

	@Autowired
	private PlatformTransactionManager transactionManager;

	@Autowired
	private MockMvcTester mvc;

	@Autowired
	private JsonMapper json;

	@Autowired
	private ApplicationContext application;

	@Test
	void fillsAnEmptyDatabaseOnTheFirstStart() {
		assertThat(countBy("users", "role")).isEqualTo(Map.of("ADMIN", 2L, "AGENT", 3L, "CUSTOMER", 15L));
		assertThat(count("tickets")).isEqualTo(DemoContent.load().tickets().size());
		assertThat(countBy("tickets", "status"))
			.containsOnlyKeys("OPEN", "IN_PROGRESS", "WAITING_ON_CUSTOMER", "RESOLVED", "CLOSED")
			.allSatisfy((status, count) -> assertThat(count).isGreaterThanOrEqualTo(5));
		assertThat(count("ticket_comments where internal")).isPositive();
		assertThat(count("ticket_comments where source = 'SYSTEM'")).isPositive();
		assertThat(count("ticket_events where type = 'ESCALATED'")).isPositive();
		assertThat(count("tickets where category_id is null")).isBetween(1L, 15L);
		assertThat(jdbc.sql("select count(distinct category_id) from tickets").query(Long.class).single()).isEqualTo(6);
	}

	/** The demo admin must not count as the first admin. */
	@Test
	void theRealAdminIsCreatedToo() {
		assertThat(count("users where email = 'owner@example.com' and role = 'ADMIN'")).isOne();
	}

	@Test
	void everythingHappensInOrder() {
		// Numbers go up with time, as if the tickets had been created one after the other.
		assertThat(jdbc.sql("select id from tickets order by created_at").query(Long.class).list()).isSorted();
		assertThat(jdbc.sql("select id from ticket_comments order by created_at, id").query(Long.class).list()).isSorted();
		assertThat(jdbc.sql("select id from ticket_events order by created_at, id").query(Long.class).list()).isSorted();
		assertThat(count("tickets t join users u on u.id = t.customer_id where u.created_at > t.created_at")).isZero();
		// Every ticket starts with its own CREATED event.
		assertThat(jdbc.sql("""
				select count(*) from tickets t
				where 'CREATED' = (select type from ticket_events e where e.ticket_id = t.id order by e.id limit 1)""")
			.query(Long.class)
			.single()).isEqualTo(count("tickets"));
		assertThat(count("users where last_login_at is null and email like '%@northbridge.example'")).isZero();
	}

	/** Nobody is told about things that never really happened. Emails are sent for notifications only. */
	@Test
	void nobodyIsNotified() {
		assertThat(count("notifications")).isZero();
	}

	/** Otherwise they would raise priorities and send emails about old tickets right after the start. */
	@Test
	void theJobsHaveNothingLeftToDo() {
		Instant now = Instant.now();

		assertThat(tickets.findOverdueIds(now, 0, Limit.unlimited())).isEmpty();
		assertThat(tickets.findForgottenIds(now.minus(Duration.ofDays(DemoContent.AUTO_CLOSE_DAYS)), 0, Limit.unlimited()))
			.isEmpty();
	}

	@Test
	void aSecondStartChangesNothing(CapturedOutput output) {
		List<Long> before = counts();

		assertThat(seeder.seed()).isEqualTo(Outcome.ALREADY_THERE);

		assertThat(counts()).isEqualTo(before);
		assertThat(output).contains("Demo data is already there");
	}

	@Test
	@Transactional
	void saysWhatItDidButNoPassword(CapturedOutput output) {
		clear();

		assertThat(seeder.seed()).isEqualTo(Outcome.CREATED);

		assertThat(output).contains("Created the demo data: 19 people, 84 tickets")
			.doesNotContain("Test-admin-1", "Test-agent-1", "Test-customer-1");
	}

	@Test
	@Transactional
	void aDatabaseWithOtherTicketsIsLeftAlone(CapturedOutput output) {
		clear();
		jdbc.sql("""
				with customer as (
				    insert into users (email, password_hash, full_name, role, created_at, updated_at)
				    values ('real@example.com', 'hash', 'A real customer', 'CUSTOMER', now(), now()) returning id)
				insert into tickets (title, description, customer_id, first_response_due_at, resolution_due_at,
				                     created_at, updated_at)
				select 'A real ticket', 'From a real customer', id, now(), now(), now(), now() from customer""").update();

		assertThat(seeder.seed()).isEqualTo(Outcome.OTHER_TICKETS);

		assertThat(count("users")).isOne();
		assertThat(count("tickets")).isOne();
		assertThat(output).contains("No demo data was created");
	}

	@Test
	@Transactional
	void withoutPasswordsTheStartFails() {
		clear();

		assertThatIllegalStateException().isThrownBy(() -> runWith(new DemoProperties("", "", "")))
			.withMessageContaining("DEMO_ADMIN_PASSWORD");

		assertThat(count("users")).isZero();
	}

	@Test
	@Transactional
	void thePasswordOfTheRealAdminIsRefused() {
		clear();

		assertThatIllegalStateException()
			.isThrownBy(() -> runWith(new DemoProperties("Test-admin-1", "Real-owner-1", "Test-customer-1")))
			.withMessageContaining("must all be different");

		assertThat(count("users")).isZero();
	}

	/** These tests run without the dev profile, like a public demo. */
	@Test
	@Transactional
	void theAdminPasswordFromTheRepositoryIsRefused() {
		clear();

		assertThatIllegalStateException()
			.isThrownBy(() -> runWith(new DemoProperties("Local-admin-2026", "agent-2026", "customer-2026")))
			.withMessageContaining("only works with the dev profile");

		assertThat(count("users")).isZero();
	}

	/** People without tickets would look like finished demo data to the next start. */
	@Test
	@Transactional
	void everythingIsRolledBackWhenATicketFails() {
		clear();
		SlaPolicyService broken = mock();
		when(broken.dueTimes(any(), any())).thenThrow(new IllegalStateException("broken on purpose"));

		assertThatIllegalStateException().isThrownBy(() -> runWith(broken)).withMessage("broken on purpose");

		// The seeder takes part in the transaction of this test, so it can only mark it.
		assertThat(transactionManager.getTransaction(null).isRollbackOnly()).isTrue();
	}

	@ParameterizedTest
	@CsvSource({ "meenakshi.raghavan, Test-admin-1, ADMIN", "kavita.iyer, Test-agent-1, AGENT",
			"aarav.mehta, Test-customer-1, CUSTOMER" })
	void demoPeopleCanSignIn(String person, String password, String role) {
		assertThat(mvc.get().uri("/api/v1/auth/me").header("Authorization", signIn(person, password))).hasStatusOk()
			.bodyJson()
			.extractingPath("$.role")
			.isEqualTo(role);
	}

	@Test
	void theReportAgreesWithTheTickets() {
		long active = count("tickets where status in ('OPEN', 'IN_PROGRESS', 'WAITING_ON_CUSTOMER')");

		assertThat(mvc.get()
			.uri("/api/v1/reports/summary")
			.header("Authorization", signIn("meenakshi.raghavan", "Test-admin-1"))).hasStatusOk()
			.bodyJson()
			.convertTo(ReportSummaryResponse.class)
			.satisfies(report -> {
				assertThat(report.tickets().backlog()).isEqualTo(active);
				assertThat(report.current().active()).isEqualTo(active);
				assertThat(report.firstResponseTime().medianMinutes()).isPositive();
				assertThat(report.resolutionTime().medianMinutes()).isPositive();
				assertThat(report.agents()).hasSize(5);
			});
	}

	private String signIn(String person, String password) {
		var result = mvc.post()
			.uri("/api/v1/auth/login")
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"email\": \"%s@northbridge.example\", \"password\": \"%s\"}".formatted(person, password))
			.exchange();
		assertThat(result).hasStatusOk();
		return "Bearer " + json.readTree(result.getResponse().getContentAsByteArray()).get("accessToken").asString();
	}

	/** Runs a seeder that gets this bean in place of the application's own. */
	@SuppressWarnings("unchecked")
	private void runWith(Object replacement) {
		Class<Object> type = (Class<Object>) (replacement instanceof SlaPolicyService ? SlaPolicyService.class
				: replacement.getClass());
		try (var context = new AnnotationConfigApplicationContext()) {
			context.setParent(application);
			context.registerBean(type, () -> replacement, bean -> bean.setPrimary(true));
			context.register(DemoDataSeeder.class);
			context.refresh();
			context.getBean(DemoDataSeeder.class).run(null);
		}
	}

	private void clear() {
		jdbc.sql("truncate users, tickets cascade").update();
	}

	private List<Long> counts() {
		return List.of(count("users"), count("tickets"), count("ticket_comments"), count("ticket_events"));
	}

	// --- the knowledge base ---

	@Test
	void putsTheInstitutesPolicyDocumentsIntoTheKnowledgeBase() {
		List<String> filenames = jdbc.sql("select filename from kb_documents order by filename")
			.query(String.class)
			.list();

		assertThat(filenames).containsExactly("admissions.md", "code-of-conduct.md", "exams-and-results.md",
				"fees-and-refunds.md", "hostel.md", "it-and-accounts.md", "scholarships.md",
				"timetable-and-batch-changes.md");
		assertThat(jdbc.sql("select title from kb_documents where filename = 'fees-and-refunds.md'")
			.query(String.class)
			.single()).isEqualTo("Fees and refunds");
		assertThat(count("kb_documents where content_type <> 'text/markdown'")).isZero();
		assertThat(count("kb_documents where length(content) = 0")).isZero();
	}

	@Test
	void theDocumentsAreUploadedByTheDemoAdminAndNobodyElse() {
		assertThat(count("kb_documents d join users u on u.id = d.uploaded_by where u.role <> 'ADMIN'")).isZero();
		assertThat(jdbc.sql("select count(distinct uploaded_by) from kb_documents").query(Long.class).single()).isOne();
	}

	@Test
	void withNoAiServiceTheDocumentsAreStoredAndLeftWaitingRatherThanFailed() {
		// What the public demo looks like: the AI is switched off there, so this is the normal state
		// and not an edge case. Nothing failed, so nothing says FAILED, and there is no error message
		// for an admin to worry about.
		assertThat(countBy("kb_documents", "status")).containsOnlyKeys("PENDING");
		assertThat(count("kb_documents where error_message is not null")).isZero();
		assertThat(count("kb_documents where chunk_count <> 0")).isZero();
		assertThat(count("ai.kb_chunks")).isZero();
	}

	@Test
	void aSecondStartFindsTheDocumentsAlreadyThereAndUploadsNothing() {
		long before = count("kb_documents");

		assertThat(knowledgeBaseSeeder.seed()).isZero();

		assertThat(count("kb_documents")).isEqualTo(before);
	}

	private long count(String from) {
		return jdbc.sql("select count(*) from " + from).query(Long.class).single();
	}

	private Map<String, Long> countBy(String table, String column) {
		Map<String, Long> counts = new TreeMap<>();
		jdbc.sql("select " + column + ", count(*) from " + table + " group by 1")
			.query(row -> {
				counts.put(row.getString(1), row.getLong(2));
			});
		return counts;
	}

}
