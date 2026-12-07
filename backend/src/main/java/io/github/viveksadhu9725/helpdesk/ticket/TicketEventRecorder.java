package io.github.viveksadhu9725.helpdesk.ticket;

import java.time.ZoneOffset;

import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Writes the history of tickets. It runs in the transaction of the change, so the change and its
 * event are saved together or not at all. If the event can't be written, the change fails too.
 */
@Component
class TicketEventRecorder {

	private final JdbcClient jdbc;

	TicketEventRecorder(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	/** With JDBC, because Hibernate is in the middle of a flush (see {@link TicketChangePublisher}). */
	@EventListener
	@Transactional(propagation = Propagation.MANDATORY)
	void record(TicketChange change) {
		jdbc.sql("""
				insert into ticket_events (ticket_id, type, actor_id, actor_role, old_value, new_value, created_at)
				values (:ticketId, :type, :actorId, :actorRole, :oldValue, :newValue, :createdAt)""")
			.param("ticketId", change.ticketId())
			.param("type", change.type().name())
			.param("actorId", change.actorId())
			.param("actorRole", change.actorRole() == null ? null : change.actorRole().name())
			.param("oldValue", change.oldValue())
			.param("newValue", change.newValue())
			.param("createdAt", change.at().atOffset(ZoneOffset.UTC))
			.update();
	}

}
