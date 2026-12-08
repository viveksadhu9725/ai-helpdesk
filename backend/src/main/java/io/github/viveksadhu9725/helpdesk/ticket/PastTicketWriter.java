package io.github.viveksadhu9725.helpdesk.ticket;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Stream;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

import io.github.viveksadhu9725.helpdesk.user.User;

/**
 * Saves {@link PastTicket}s with their comments and history. It must run in a transaction.
 *
 * <p>With JDBC and not with Hibernate: saving an entity announces its changes (see
 * {@link TicketChangePublisher}), and people would get notifications and emails about things that never
 * happened. A few batches are also much faster than one insert after the other.
 */
public final class PastTicketWriter {

	/** A row that belongs to a ticket, which only has an id here. */
	private record Entry<T>(long ticketId, T value) {
	}

	private final NamedParameterJdbcTemplate jdbc;

	public PastTicketWriter(NamedParameterJdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/** Ids are given out by time, as they would have been: of the tickets, the comments and the history. */
	public void insert(List<PastTicket> tickets) {
		List<PastTicket> sorted = tickets.stream()
			.sorted(Comparator.comparing(past -> past.ticket().getCreatedAt()))
			.toList();
		Map<PastTicket, Long> ids = reserveIds(sorted);
		insertTickets(sorted, ids);
		insertComments(entries(sorted, ids, PastTicket::comments, TicketComment::getCreatedAt));
		insertChanges(entries(sorted, ids, PastTicket::changes, TicketChange::at));
	}

	/** Comments and history need the id of their ticket, and a batch doesn't return the ids it creates. */
	private Map<PastTicket, Long> reserveIds(List<PastTicket> tickets) {
		List<Long> free = jdbc.queryForList("""
				select nextval(pg_get_serial_sequence('tickets', 'id')) as id
				from generate_series(1, :count) order by id""", Map.of("count", tickets.size()), Long.class);
		Map<PastTicket, Long> ids = new IdentityHashMap<>();
		for (int i = 0; i < tickets.size(); i++) {
			ids.put(tickets.get(i), free.get(i));
		}
		return ids;
	}

	private void insertTickets(List<PastTicket> tickets, Map<PastTicket, Long> ids) {
		insert("""
				insert into tickets (id, title, description, status, priority, category_id, customer_id, assignee_id,
				    first_response_due_at, resolution_due_at, first_responded_at, resolved_at, closed_at,
				    first_response_breached, resolution_breached, escalated_at, escalation_reason, created_at, updated_at)
				overriding system value
				values (:id, :title, :description, :status, :priority, :category, :customer, :assignee,
				    :firstResponseDueAt, :resolutionDueAt, :firstRespondedAt, :resolvedAt, :closedAt,
				    :firstResponseBreached, :resolutionBreached, :escalatedAt, :escalationReason, :createdAt, :updatedAt)""",
				tickets.stream().map(past -> row(ids.get(past), past.ticket())));
	}

	private static MapSqlParameterSource row(long id, Ticket ticket) {
		return new MapSqlParameterSource("id", id).addValue("title", ticket.getTitle())
			.addValue("description", ticket.getDescription())
			.addValue("status", ticket.getStatus().name())
			.addValue("priority", ticket.getPriority().name())
			.addValue("category", ticket.getCategory() == null ? null : ticket.getCategory().getId())
			.addValue("customer", ticket.getCustomer().getId())
			.addValue("assignee", id(ticket.getAssignee()))
			.addValue("firstResponseDueAt", utc(ticket.getFirstResponseDueAt()))
			.addValue("resolutionDueAt", utc(ticket.getResolutionDueAt()))
			.addValue("firstRespondedAt", utc(ticket.getFirstRespondedAt()))
			.addValue("resolvedAt", utc(ticket.getResolvedAt()))
			.addValue("closedAt", utc(ticket.getClosedAt()))
			.addValue("firstResponseBreached", ticket.isFirstResponseBreached())
			.addValue("resolutionBreached", ticket.isResolutionBreached())
			.addValue("escalatedAt", utc(ticket.getEscalatedAt()))
			.addValue("escalationReason", ticket.getEscalationReason())
			.addValue("createdAt", utc(ticket.getCreatedAt()))
			.addValue("updatedAt", utc(ticket.getUpdatedAt()));
	}

	private void insertComments(Stream<Entry<TicketComment>> comments) {
		insert("""
				insert into ticket_comments (ticket_id, author_id, author_role, body, internal, source, created_at)
				values (:ticket, :author, :role, :body, :internal, :source, :createdAt)""",
				comments.map(entry -> {
					TicketComment comment = entry.value();
					return new MapSqlParameterSource("ticket", entry.ticketId()).addValue("author", id(comment.getAuthor()))
						.addValue("role", name(comment.getAuthorRole()))
						.addValue("body", comment.getBody())
						.addValue("internal", comment.isInternal())
						.addValue("source", comment.getSource().name())
						.addValue("createdAt", utc(comment.getCreatedAt()));
				}));
	}

	private void insertChanges(Stream<Entry<TicketChange>> changes) {
		insert("""
				insert into ticket_events (ticket_id, type, actor_id, actor_role, old_value, new_value, created_at)
				values (:ticket, :type, :actor, :role, :oldValue, :newValue, :createdAt)""", changes.map(entry -> {
			TicketChange change = entry.value();
			return new MapSqlParameterSource("ticket", entry.ticketId()).addValue("type", change.type().name())
				.addValue("actor", change.actorId())
				.addValue("role", name(change.actorRole()))
				.addValue("oldValue", change.oldValue())
				.addValue("newValue", change.newValue())
				.addValue("createdAt", utc(change.at()));
		}));
	}

	private static <T> Stream<Entry<T>> entries(List<PastTicket> tickets, Map<PastTicket, Long> ids,
			Function<PastTicket, List<T>> values, Function<T, Instant> time) {
		return tickets.stream()
			.flatMap(past -> values.apply(past).stream().map(value -> new Entry<>(ids.get(past), value)))
			// Keeps the order of those at the same moment.
			.sorted(Comparator.comparing(entry -> time.apply(entry.value())));
	}

	private void insert(String sql, Stream<? extends SqlParameterSource> rows) {
		jdbc.batchUpdate(sql, rows.toArray(SqlParameterSource[]::new));
	}

	private static Long id(User user) {
		return user == null ? null : user.getId();
	}

	private static String name(Enum<?> value) {
		return value == null ? null : value.name();
	}

	private static OffsetDateTime utc(Instant instant) {
		return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
	}

}
