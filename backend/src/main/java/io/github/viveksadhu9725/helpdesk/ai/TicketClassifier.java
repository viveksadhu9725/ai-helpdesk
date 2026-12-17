package io.github.viveksadhu9725.helpdesk.ai;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

import io.github.viveksadhu9725.helpdesk.ai.dto.ClassifyRequest;
import io.github.viveksadhu9725.helpdesk.ai.dto.ClassifyResult;
import io.github.viveksadhu9725.helpdesk.category.CategoryRepository;
import io.github.viveksadhu9725.helpdesk.ticket.TicketClassificationService;
import io.github.viveksadhu9725.helpdesk.ticket.TicketClassificationService.TicketText;

/**
 * Asks the AI service what a ticket is about and writes the answer onto the ticket, on a thread of its
 * own.
 *
 * <p>One round is three steps on purpose, and the middle one is deliberately outside any transaction:
 *
 * <ol>
 * <li>mark the ticket as being classified, and commit that;</li>
 * <li>call the AI service, which may take up to 25 seconds;</li>
 * <li>write what came back, or that nothing did.</li>
 * </ol>
 *
 * <p>Nothing that happens here may reach the person who created the ticket. Their ticket was created
 * and committed before this thread started; a classification that fails is a ticket without a
 * suggestion, which is what every ticket looked like before this feature existed.
 *
 * <p>This work is not counted against {@link AiRateLimiter}. That limit exists so that one account
 * cannot spend the institute's whole provider quota, and it is keyed on an authenticated user id -
 * this call has no user behind it, it is the application reacting to a commit. What bounds it is the
 * rate at which tickets can be created, which has limits of its own, and one classification per ticket
 * for the life of that ticket.
 */
@Component
public class TicketClassifier {

	private static final Logger log = LoggerFactory.getLogger(TicketClassifier.class);

	private final AiClient aiClient;

	private final TicketClassificationService classification;

	private final CategoryRepository categories;

	public TicketClassifier(AiClient aiClient, TicketClassificationService classification,
			CategoryRepository categories) {
		this.aiClient = aiClient;
		this.classification = classification;
		this.categories = categories;
	}

	/**
	 * Classifies one ticket, if there is any point in asking. Never throws: the caller is an event
	 * listener on a background thread, and there is nobody left to tell.
	 *
	 * @param ticketId the ticket that was just created
	 */
	@Async(AiConfig.AI_EXECUTOR)
	public void classify(long ticketId) {
		if (!aiClient.isEnabled()) {
			// Asked again here, and not only by the listener: this method is public, and with the AI
			// off a call would otherwise mark the ticket PENDING and then throw, leaving it PENDING.
			return;
		}
		try {
			TicketText text = classification.startClassifying(ticketId).orElse(null);
			if (text == null) {
				return;
			}
			ClassifyResult answer = ask(ticketId, text);
			if (answer == null) {
				// The AI service could not answer. The ticket says FAILED, so the next person to look
				// at it can see that it was asked.
				write(ticketId, () -> classification.markFailed(ticketId));
				return;
			}
			write(ticketId, () -> classification.store(ticketId, answer.categoryId(), answer.priority(),
					answer.confidence()));
		}
		catch (RuntimeException | Error ex) {
			// A bug here must not disappear into a background thread, and must not be reported as the
			// ticket's own problem either. The ticket keeps whatever status it last had.
			log.error("Classifying ticket {} failed", ticketId, ex);
		}
	}

	/**
	 * The AI service's answer, or null if it could not give one.
	 *
	 * <p>One WARN naming the ticket, and never a word of the ticket itself: the id is what somebody
	 * needs to find it, and the title and the description are the customer's own words and their
	 * problem. {@link AiClient} has already logged what actually went wrong.
	 */
	private ClassifyResult ask(long ticketId, TicketText text) {
		try {
			return aiClient.classify(new ClassifyRequest(text.title(), text.description(), choices()));
		}
		catch (AiUnavailableException ex) {
			log.warn("The AI service could not classify ticket {}: {}", ticketId, ex.getMessage());
			return null;
		}
	}

	/**
	 * The categories a ticket may be put in. Only the active ones: an admin switches a category off to
	 * stop new tickets landing in it, and suggesting it would be the one way round that.
	 *
	 * <p>Their descriptions go with them. That column exists for exactly this - it is what the model
	 * reads to tell "Billing / Fees" from "Academics" - so a category whose description is vague gets
	 * vague suggestions, which is worth knowing.
	 */
	private List<ClassifyRequest.Choice> choices() {
		return categories.findByActiveTrue()
			.stream()
			.map(category -> new ClassifyRequest.Choice(category.getId(), category.getName(),
					category.getDescription()))
			.sorted((first, second) -> Long.compare(first.id(), second.id()))
			.toList();
	}

	/**
	 * Writes the outcome, or gives up on it.
	 *
	 * <p>An agent may have changed the same ticket while the AI was thinking - which is the likeliest
	 * moment for it, because a new ticket is what an agent picks up. The ticket carries a version, so
	 * this write either lands on what it read or fails; when it fails, the suggestion is dropped and
	 * said so in the log.
	 *
	 * <p>Dropping it is the cheap side of the trade. A stale suggestion is worth less than a failed
	 * save, retrying means asking a model again and paying for it, and whoever just edited the ticket
	 * knows more about it than the model does. The ticket is left saying {@code PENDING}, which is
	 * untidy and honest: the AI was asked and nothing came of it.
	 */
	private void write(long ticketId, Runnable write) {
		try {
			write.run();
		}
		catch (OptimisticLockingFailureException ex) {
			log.warn("The AI's suggestion for ticket {} was dropped: somebody else changed the ticket while the "
					+ "AI was working on it", ticketId);
		}
	}

}
