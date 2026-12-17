package io.github.viveksadhu9725.helpdesk.ai;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.stereotype.Component;

import io.github.viveksadhu9725.helpdesk.ai.dto.AiMeta;

/**
 * Asks the AI service once, at startup, what it is running with, and writes the answer into the
 * backend's own log.
 *
 * <p>The question worth answering is which provider is on the other end. A deployment whose AI
 * service came up on the scripted provider - no key, no quota, answers from a list - looks exactly
 * like one talking to a real model from the backend's side: the calls succeed, the suggestions
 * arrive, and they are nonsense. One line in the backend's log at startup is what makes that
 * visible to whoever is reading the backend's log, which is where somebody looks first.
 *
 * <p>It must never stop the backend from starting, so it runs on a thread of its own after the
 * application is ready and serving, and anything it throws becomes a warning. The AI service being
 * down is a normal state of affairs - it is a separate deployment, and every AI feature is an
 * addition to a ticket rather than the thing that creates it.
 */
@Component
class AiServiceAnnouncer implements ApplicationListener<ApplicationReadyEvent> {

	private static final Logger log = LoggerFactory.getLogger(AiServiceAnnouncer.class);

	private final AiClient client;

	AiServiceAnnouncer(AiClient client) {
		this.client = client;
	}

	@Override
	public void onApplicationEvent(ApplicationReadyEvent event) {
		if (!this.client.isEnabled()) {
			// AiClient has already said so at startup; saying it twice helps nobody.
			return;
		}
		// A daemon thread rather than the one that is starting the application: the client waits up
		// to 25 seconds for an answer, and nothing about this question is worth holding a start for.
		// Daemon, so a shutdown that arrives while it is still waiting is not held up either.
		Thread.ofPlatform().name("ai-service-announcer").daemon(true).start(this::announce);
	}

	/** Package-private so the test can ask the question without racing a thread. */
	void announce() {
		try {
			AiMeta meta = this.client.meta();
			log.info("The AI service answered: provider {}, embeddings of {} numbers, prompts {}",
					meta.shortDescription(), meta.embeddingDimensions(),
					meta.promptVersions().isEmpty() ? "none yet" : meta.promptVersions());
			if ("fake".equals(meta.provider())) {
				log.warn("The AI service is running the scripted provider, so every AI answer is made up. "
						+ "Set LLM_PROVIDER on the AI service to talk to a real model.");
			}
		}
		catch (AiUnavailableException ex) {
			// Already logged with its cause by the client; this says what the consequence is.
			log.warn("Could not ask the AI service what it is running with. The backend has started anyway; "
					+ "AI features will answer 503 until the service is back.");
		}
		catch (RuntimeException ex) {
			// Anything unforeseen here must still not look like a broken start.
			log.warn("Could not ask the AI service what it is running with. The backend has started anyway.", ex);
		}
	}

}
