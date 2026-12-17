package io.github.viveksadhu9725.helpdesk.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.stubbing.Stubber;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

import io.github.viveksadhu9725.helpdesk.ai.dto.ClassifyRequest;
import io.github.viveksadhu9725.helpdesk.ai.dto.ClassifyResult;
import io.github.viveksadhu9725.helpdesk.category.Category;
import io.github.viveksadhu9725.helpdesk.category.CategoryRepository;
import io.github.viveksadhu9725.helpdesk.sla.Priority;
import io.github.viveksadhu9725.helpdesk.ticket.TicketClassificationService;
import io.github.viveksadhu9725.helpdesk.ticket.TicketClassificationService.TicketText;

/**
 * What one round of classification does, and - mostly - what it does when something goes wrong. Every
 * one of these is a case the background thread has to survive, because there is nobody left to tell.
 */
class TicketClassifierTest {

	private static final long TICKET = 1042L;

	private static final TicketText TEXT = new TicketText("Charged twice for this term's fees",
			"The fee left my account twice on Monday.");

	private static final ClassifyResult SUGGESTION = new ClassifyResult(2L, Priority.HIGH, new BigDecimal("0.91"),
			"A duplicate payment.");

	private AiClient aiClient;

	private TicketClassificationService classification;

	private CategoryRepository categories;

	private TicketClassifier classifier;

	@BeforeEach
	void aClassifierOverStubs() {
		this.aiClient = mock(AiClient.class);
		this.classification = mock(TicketClassificationService.class);
		this.categories = mock(CategoryRepository.class);
		when(this.aiClient.isEnabled()).thenReturn(true);
		when(this.classification.startClassifying(TICKET)).thenReturn(Optional.of(TEXT));
		when(this.categories.findByActiveTrue()).thenReturn(List.of(category(2L, "Billing / Fees"),
				category(7L, "Technical")));
		this.classifier = new TicketClassifier(this.aiClient, this.classification, this.categories);
	}

	@Test
	void storesWhatTheAiChose() {
		when(this.aiClient.classify(any())).thenReturn(SUGGESTION);

		this.classifier.classify(TICKET);

		verify(this.classification).store(TICKET, 2L, Priority.HIGH, new BigDecimal("0.910"));
		verify(this.classification, never()).markFailed(anyLong());
	}

	@Test
	void sendsTheTicketAndEveryActiveCategoryWithItsDescription() {
		when(this.aiClient.classify(any())).thenReturn(SUGGESTION);

		this.classifier.classify(TICKET);

		ArgumentCaptor<ClassifyRequest> sent = ArgumentCaptor.forClass(ClassifyRequest.class);
		verify(this.aiClient).classify(sent.capture());
		assertThat(sent.getValue().title()).isEqualTo(TEXT.title());
		assertThat(sent.getValue().description()).isEqualTo(TEXT.description());
		// The descriptions go too: they are what the model reads to tell one category from another.
		assertThat(sent.getValue().categories()).containsExactly(
				new ClassifyRequest.Choice(2L, "Billing / Fees", "About Billing / Fees"),
				new ClassifyRequest.Choice(7L, "Technical", "About Technical"));
	}

	@Test
	void theTicketIsMarkedAsBeingClassifiedBeforeTheCallGoesOut() {
		// So that a crash in the middle of a 25-second call leaves a ticket that says the AI was
		// asked, instead of one indistinguishable from a ticket nobody ever asked about.
		when(this.aiClient.classify(any())).thenReturn(SUGGESTION);

		this.classifier.classify(TICKET);

		InOrder order = inOrder(this.classification, this.aiClient);
		order.verify(this.classification).startClassifying(TICKET);
		order.verify(this.aiClient).classify(any());
		order.verify(this.classification).store(eq(TICKET), any(), any(), any());
	}

	/**
	 * The three writes each run in a transaction of their own and the call runs in none, which is what
	 * makes the order above mean anything: without it, PENDING would still be sitting uncommitted in
	 * the same transaction as everything else and nobody could see it.
	 */
	@Test
	void theWritesAreTransactionsOfTheirOwnAndTheCallIsNot() throws Exception {
		for (String write : List.of("startClassifying", "store", "markFailed")) {
			assertThat(methodNamed(TicketClassificationService.class, write).isAnnotationPresent(Transactional.class))
				.as("%s must be a transaction of its own", write)
				.isTrue();
		}
		assertThat(methodNamed(TicketClassifier.class, "classify").isAnnotationPresent(Transactional.class))
			.as("the AI call must not hold a transaction open for as long as it lasts")
			.isFalse();
	}

	@Test
	void doesNothingAtAllWhenTheAiIsSwitchedOff() {
		// A deployment without an AI service must behave exactly as it did before this feature: the
		// ticket keeps NONE, nothing is written, and nothing is said about it.
		when(this.aiClient.isEnabled()).thenReturn(false);

		this.classifier.classify(TICKET);

		verifyNoInteractions(this.classification);
		verify(this.aiClient, never()).classify(any());
	}

	@Test
	void asksNothingAboutATicketThatIsGoneOrFinishedOrAlreadyClassified() {
		when(this.classification.startClassifying(TICKET)).thenReturn(Optional.empty());

		this.classifier.classify(TICKET);

		verify(this.aiClient, never()).classify(any());
		verify(this.classification, never()).store(anyLong(), any(), any(), any());
	}

	@Test
	void marksTheTicketFailedWhenTheAiServiceCannotAnswer() {
		when(this.aiClient.classify(any())).thenThrow(new AiUnavailableException("The AI service is away."));

		this.classifier.classify(TICKET);

		verify(this.classification).markFailed(TICKET);
		verify(this.classification, never()).store(anyLong(), any(), any(), any());
	}

	@Test
	void dropsTheSuggestionWhenSomebodyElseChangedTheTicketMeanwhile() {
		// A new ticket is exactly what an agent picks up, so this is a normal race and not a fault. A
		// stale suggestion is worth less than a failed save, and the agent knows more than the model.
		when(this.aiClient.classify(any())).thenReturn(SUGGESTION);
		doThrowOptimisticLock().when(this.classification).store(anyLong(), any(), any(), any());

		assertThatCode(() -> this.classifier.classify(TICKET)).doesNotThrowAnyException();

		// Not turned into a failure of the AI: the AI answered perfectly well.
		verify(this.classification, never()).markFailed(anyLong());
	}

	@Test
	void dropsTheFailureMarkTooWhenThatLosesTheSameRace() {
		when(this.aiClient.classify(any())).thenThrow(new AiUnavailableException("The AI service is away."));
		doThrowOptimisticLock().when(this.classification).markFailed(anyLong());

		assertThatCode(() -> this.classifier.classify(TICKET)).doesNotThrowAnyException();
	}

	@Test
	void aBugDoesNotEscapeIntoTheBackgroundThread() {
		when(this.aiClient.classify(any())).thenThrow(new IllegalStateException("something nobody expected"));

		assertThatCode(() -> this.classifier.classify(TICKET)).doesNotThrowAnyException();
	}

	private static Stubber doThrowOptimisticLock() {
		return doThrow(new OptimisticLockingFailureException("the ticket changed meanwhile"));
	}

	private static Method methodNamed(Class<?> type, String name) {
		return Arrays.stream(type.getDeclaredMethods())
			.filter(method -> method.getName().equals(name))
			.findFirst()
			.orElseThrow(() -> new AssertionError(type.getSimpleName() + " has no method " + name));
	}

	private static Category category(long id, String name) {
		Category category = new Category(name, "About " + name);
		ReflectionTestUtils.setField(category, "id", id);
		return category;
	}

}
