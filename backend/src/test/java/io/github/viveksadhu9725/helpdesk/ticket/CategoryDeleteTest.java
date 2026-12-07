package io.github.viveksadhu9725.helpdesk.ticket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.viveksadhu9725.helpdesk.IntegrationTest;
import io.github.viveksadhu9725.helpdesk.TestUsers;
import io.github.viveksadhu9725.helpdesk.category.CategoryService;
import io.github.viveksadhu9725.helpdesk.category.dto.UpdateCategoryRequest;
import io.github.viveksadhu9725.helpdesk.common.error.RequestValidationException;
import io.github.viveksadhu9725.helpdesk.ticket.dto.CreateTicketRequest;
import io.github.viveksadhu9725.helpdesk.user.Role;
import io.github.viveksadhu9725.helpdesk.user.User;

/**
 * Deleting a category that tickets use only deactivates it, also when the delete and a new ticket
 * happen at the same moment. {@code CategoryApiTest} covers deleting an unused one.
 */
@IntegrationTest
class CategoryDeleteTest {

	@Autowired
	private MockMvcTester mvc;

	@Autowired
	private TestUsers testUsers;

	@Autowired
	private TicketService ticketService;

	@Autowired
	private CategoryService categoryService;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private PlatformTransactionManager transactionManager;

	private User admin;

	private User customer;

	private long categoryId;

	@BeforeEach
	void setUp() {
		admin = testUsers.create(Role.ADMIN);
		customer = testUsers.create(Role.CUSTOMER);
		categoryId = jdbc.queryForObject("insert into categories (name, created_at, updated_at) "
				+ "values (?, now(), now()) returning id", Long.class, "Delete test " + UUID.randomUUID());
	}

	@Test
	void deletingACategoryThatATicketUsesDeactivatesItAndTheTicketKeepsIt() {
		long ticketId = createTicket();

		var result = mvc.delete()
			.uri("/api/v1/categories/{id}", categoryId)
			.header(HttpHeaders.AUTHORIZATION, testUsers.bearer(admin))
			.exchange();

		assertThat(result).hasStatus(HttpStatus.NO_CONTENT);
		assertThat(categoryIsActive()).isFalse();
		assertThat(ticketService.get(customer.getId(), ticketId).category().id()).isEqualTo(categoryId);
	}

	@Test
	void aCategoryThatIsOnlySuggestedForATicketIsInUseToo() {
		long ticketId = ticketService
			.create(customer.getId(), new CreateTicketRequest("Wi-Fi is down", "No network since morning.", null, null, null))
			.id();
		jdbc.update("update tickets set ai_suggested_category_id = ? where id = ?", categoryId, ticketId);

		categoryService.delete(admin.getId(), categoryId);

		assertThat(categoryIsActive()).isFalse();
	}

	/** Without the lock in ticket creation, the delete sees no ticket and fails on the foreign key. */
	@Test
	void aDeleteWaitsForATicketThatIsBeingCreatedAndThenDeactivates() throws Exception {
		runWhileUncommitted(this::createTicket, () -> categoryService.delete(admin.getId(), categoryId)).get(30,
				TimeUnit.SECONDS);

		assertThat(categoryIsActive()).isFalse();
	}

	/** Without the lock, the ticket is saved with a category that is gone and fails on the foreign key. */
	@Test
	void aTicketWaitsForACategoryThatIsBeingDeletedAndIsThenRefused() throws Exception {
		Future<?> create = runWhileUncommitted(() -> categoryService.delete(admin.getId(), categoryId),
				this::createTicket);

		assertThatExceptionOfType(ExecutionException.class).isThrownBy(() -> create.get(30, TimeUnit.SECONDS))
			.withCauseInstanceOf(RequestValidationException.class);
	}

	/**
	 * The edit must read the category after the delete has committed. Working on an older copy, it
	 * would write back "active" together with the new description.
	 */
	@Test
	void anEditDuringADeleteDoesNotReactivateTheCategory() throws Exception {
		createTicket();
		UpdateCategoryRequest newText = new UpdateCategoryRequest(null, "New text", null);

		runWhileUncommitted(() -> categoryService.delete(admin.getId(), categoryId),
				() -> categoryService.update(admin.getId(), categoryId, newText))
			.get(30, TimeUnit.SECONDS);

		assertThat(categoryIsActive()).isFalse();
	}

	/**
	 * Runs {@code first} in a transaction that only commits once {@code second}, started in another
	 * thread, waits for a lock (or is finished).
	 */
	private Future<?> runWhileUncommitted(Runnable first, Runnable second) throws Exception {
		ExecutorService thread = Executors.newSingleThreadExecutor();
		try {
			CountDownLatch applied = new CountDownLatch(1);
			Future<?> other = thread.submit(() -> {
				applied.await();
				second.run();
				return null;
			});
			new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
				first.run();
				applied.countDown();
				waitUntilDoneOrWaitingForALock(other);
			});
			return other;
		}
		finally {
			thread.shutdown();
		}
	}

	private void waitUntilDoneOrWaitingForALock(Future<?> task) {
		for (int i = 0; i < 200; i++) {
			Integer waiting = jdbc.queryForObject("select count(*) from pg_locks where not granted", Integer.class);
			if (task.isDone() || (waiting != null && waiting > 0)) {
				return;
			}
			try {
				Thread.sleep(50);
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
				throw new IllegalStateException(ex);
			}
		}
		throw new AssertionError("The second change neither finished nor waited for a lock");
	}

	private long createTicket() {
		return ticketService
			.create(customer.getId(),
					new CreateTicketRequest("Wi-Fi is down", "No network since morning.", categoryId, null, null))
			.id();
	}

	private boolean categoryIsActive() {
		return jdbc.queryForObject("select active from categories where id = ?", Boolean.class, categoryId);
	}

}
