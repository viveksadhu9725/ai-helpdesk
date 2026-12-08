package io.github.viveksadhu9725.helpdesk.notification;

import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import io.github.viveksadhu9725.helpdesk.notification.NotificationRules.Draft;
import io.github.viveksadhu9725.helpdesk.ticket.TicketAction;

/**
 * Saves the notifications about something that happened to a ticket. With plain SQL, because it needs
 * only a few columns, and an insert that skips rows that exist already. It also keeps this background
 * work out of the Hibernate statistics, which some tests use to count the statements of a request.
 */
@Component
class NotificationWriter {

	private static final Logger log = LoggerFactory.getLogger(NotificationWriter.class);

	private record TicketRow(String number, String title, long customerId) {
	}

	private final JdbcClient jdbc;

	NotificationWriter(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	/**
	 * Everybody is told or, if something fails, nobody.
	 *
	 * @return the emails that go with the new notifications. The same action again gives none.
	 */
	@Transactional
	List<NotificationEmail> save(TicketAction action) {
		TicketRow ticket = jdbc.sql("select number, title, customer_id from tickets where id = :id")
			.param("id", action.ticketId())
			.query(TicketRow.class)
			.optional()
			.orElse(null);
		if (ticket == null) {
			log.warn("Nobody was notified about {}, because the ticket is gone", action);
			return List.of();
		}
		List<NotificationEmail> emails = new ArrayList<>();
		for (Draft draft : NotificationRules.apply(action, ticket.number(), ticket.customerId(),
				people(action.actorId(), action.assigneeId(), ticket.customerId()))) {
			if (insert(draft, action) && draft.type().isEmailed()) {
				emails.add(new NotificationEmail(draft.recipient(), draft.message(), ticket.title(),
						action.ticketId()));
			}
		}
		return emails;
	}

	/** These users, whatever became of them, and all active admins. */
	private Map<Long, Person> people(Long... ids) {
		return jdbc.sql("""
				select id, email, full_name, role, active from users
				where id = any(:ids) or (role = 'ADMIN' and active)""")
			.param("ids", Arrays.stream(ids).filter(id -> id != null).toArray(Long[]::new))
			.query(Person.class)
			.list()
			.stream()
			.collect(Collectors.toMap(Person::id, Function.identity()));
	}

	/** @return false if this person was told before */
	private boolean insert(Draft draft, TicketAction action) {
		return jdbc.sql("""
				insert into notifications (user_id, ticket_id, type, message, created_at)
				values (:userId, :ticketId, :type, :message, :createdAt)
				on conflict on constraint notifications_fact_key do nothing""")
			.param("userId", draft.recipient().id())
			.param("ticketId", action.ticketId())
			.param("type", draft.type().name())
			.param("message", draft.message())
			.param("createdAt", action.at().atOffset(ZoneOffset.UTC))
			.update() == 1;
	}

}
