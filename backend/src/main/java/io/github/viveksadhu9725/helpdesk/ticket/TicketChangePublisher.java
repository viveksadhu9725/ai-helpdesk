package io.github.viveksadhu9725.helpdesk.ticket;

import org.springframework.context.ApplicationEventPublisher;

import jakarta.persistence.PostPersist;
import jakarta.persistence.PostUpdate;

/**
 * Publishes what happened to a ticket as soon as Hibernate has written it to the database. Hibernate
 * calls this for every insert and update, so no service has to remember it. Spring Data's
 * {@code @DomainEvents} would not do: they are only published by {@code save}, and Hibernate also
 * writes changed entities that nobody saved explicitly.
 *
 * <p>Listeners run in the middle of a flush, so they must not use the {@code EntityManager} or a
 * repository. They either use JDBC, like {@link TicketEventRecorder}, or wait for the commit with
 * {@code @TransactionalEventListener}. Not in its phase {@code BEFORE_COMMIT}: that comes before
 * Hibernate's last flush and would miss the changes written there.
 *
 * <p>Spring registers {@code @EventListener} methods at the end of the startup. Code that creates
 * tickets at startup belongs in an {@code ApplicationRunner}, not in {@code @PostConstruct}.
 */
class TicketChangePublisher {

	private final ApplicationEventPublisher events;

	/** Called by Hibernate, through Spring's bean container. */
	TicketChangePublisher(ApplicationEventPublisher events) {
		this.events = events;
	}

	@PostPersist
	@PostUpdate
	void publishChanges(TicketChangeSource written) {
		written.takeChanges().forEach(events::publishEvent);
	}

}
