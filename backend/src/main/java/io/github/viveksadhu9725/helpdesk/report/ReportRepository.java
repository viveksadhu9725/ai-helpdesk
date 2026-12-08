package io.github.viveksadhu9725.helpdesk.report;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import io.github.viveksadhu9725.helpdesk.report.dto.ReportSummaryResponse.AgentWork;
import io.github.viveksadhu9725.helpdesk.report.dto.ReportSummaryResponse.BreachRate;
import io.github.viveksadhu9725.helpdesk.report.dto.ReportSummaryResponse.CategoryCount;
import io.github.viveksadhu9725.helpdesk.report.dto.ReportSummaryResponse.CurrentTickets;
import io.github.viveksadhu9725.helpdesk.report.dto.ReportSummaryResponse.Escalations;
import io.github.viveksadhu9725.helpdesk.report.dto.ReportSummaryResponse.Sla;
import io.github.viveksadhu9725.helpdesk.report.dto.ReportSummaryResponse.TicketCounts;
import io.github.viveksadhu9725.helpdesk.report.dto.ReportSummaryResponse.TimeTaken;
import io.github.viveksadhu9725.helpdesk.sla.Priority;
import io.github.viveksadhu9725.helpdesk.ticket.TicketStatus;

/**
 * The queries behind the reports, about one for each part. PostgreSQL does all the counting; no ticket is
 * loaded.
 *
 * <p>{@code resolved_at} is when a ticket was resolved; reopening clears it. {@code closed_at} without
 * {@code resolved_at} means cancelled, because the workflow has no other way to close a ticket without a
 * solution. So {@code coalesce(resolved_at, closed_at)} is when the team was done with a ticket, and null
 * while it is not.
 */
@Repository
class ReportRepository {

	static final String UNCATEGORISED = "Uncategorised";

	/** The statuses in which the team still has work to do. */
	private static final String ACTIVE = "status in ('OPEN', 'IN_PROGRESS', 'WAITING_ON_CUSTOMER')";

	/**
	 * An admin who closes an OPEN ticket, for example spam, also gets a first response saved at that same
	 * moment. Nobody was helped by it, so it doesn't count as an answer here.
	 */
	private static final String ANSWERED = "first_responded_at is not null and first_responded_at is distinct from closed_at";

	private final JdbcClient jdbc;

	ReportRepository(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	TicketCounts ticketCounts(ReportPeriod period) {
		long backlog = backlogAt(period.to());
		return in(period, """
				select
				  (select count(*) from tickets where created_at >= :from and created_at < :to) as created,
				  (select count(*) from tickets where resolved_at >= :from and resolved_at < :to) as resolved,
				  (select count(*) from tickets where closed_at >= :from and closed_at < :to) as closed,
				  (select count(*) from tickets
				   where closed_at >= :from and closed_at < :to and resolved_at is null) as cancelled""")
			.query((rs, row) -> new TicketCounts(rs.getLong("created"), rs.getLong("resolved"), rs.getLong("closed"),
					rs.getLong("cancelled"), backlog))
			.single();
	}

	/** Tickets that existed at this moment and were not resolved or cancelled before it. */
	long backlogAt(Instant moment) {
		return jdbc.sql("""
				select count(*) from tickets
				where created_at < :moment
				  and (coalesce(resolved_at, closed_at) is null or coalesce(resolved_at, closed_at) >= :moment)""")
			.param("moment", utc(moment))
			.query(Long.class)
			.single();
	}

	/** @return every status, in the order of the workflow */
	Map<TicketStatus, Long> createdByStatus(ReportPeriod period) {
		return createdBy("status", TicketStatus.class, period);
	}

	/** @return every priority, from LOW to URGENT */
	Map<Priority, Long> createdByPriority(ReportPeriod period) {
		return createdBy("priority", Priority.class, period);
	}

	private <E extends Enum<E>> Map<E, Long> createdBy(String column, Class<E> type, ReportPeriod period) {
		Map<E, Long> counts = new EnumMap<>(type);
		for (E value : type.getEnumConstants()) {
			counts.put(value, 0L);
		}
		in(period, """
				select %1$s, count(*) from tickets where created_at >= :from and created_at < :to
				group by %1$s""".formatted(column))
			.query(rs -> {
				counts.put(Enum.valueOf(type, rs.getString(1)), rs.getLong(2));
			});
		return counts;
	}

	/** By name. The tickets without a category come last. */
	List<CategoryCount> createdByCategory(ReportPeriod period) {
		return in(period, """
				with created as (
				  select category_id, count(*) as tickets from tickets
				  where created_at >= :from and created_at < :to
				  group by category_id)
				select id, name, tickets from (
				  select c.id, c.name, coalesce(created.tickets, 0) as tickets
				  from categories c left join created on created.category_id = c.id
				  where c.active or created.tickets > 0
				  union all
				  select null, :uncategorised, coalesce((select tickets from created where category_id is null), 0)
				) as counts
				order by id is null, lower(name)""")
			.param("uncategorised", UNCATEGORISED)
			.query((rs, row) -> new CategoryCount(rs.getObject("id", Long.class), rs.getString("name"),
					rs.getLong("tickets")))
			.list();
	}

	TimeTaken firstResponseTime(ReportPeriod period) {
		return timeUntil("first_responded_at", ANSWERED, period);
	}

	TimeTaken resolutionTime(ReportPeriod period) {
		return timeUntil("resolved_at", "resolved_at is not null", period);
	}

	/** From creation to the time in this column, for the tickets where that time lies in the period. */
	private TimeTaken timeUntil(String column, String condition, ReportPeriod period) {
		return in(period, """
				select count(*) as tickets,
				  coalesce(round(avg(minutes), 1), 0) as average,
				  coalesce(round((percentile_cont(0.5) within group (order by minutes))::numeric, 1), 0) as median
				from (
				  select extract(epoch from %1$s - created_at) / 60 as minutes from tickets
				  where %1$s >= :from and %1$s < :to and %2$s) as times""".formatted(column, condition))
			.query((rs, row) -> new TimeTaken(rs.getLong("tickets"), rs.getDouble("average"), rs.getDouble("median")))
			.single();
	}

	/**
	 * Of the tickets created in the period, those whose deadline was met or missed. The marks say what was
	 * missed, not the due times: those change with the priority.
	 */
	Sla sla(ReportPeriod period) {
		return in(period, """
				select
				  count(*) filter (where (%s) or first_response_breached) as response_eligible,
				  count(*) filter (where first_response_breached) as response_breached,
				  count(*) filter (where resolved_at is not null or resolution_breached) as resolution_eligible,
				  count(*) filter (where resolution_breached) as resolution_breached
				from tickets where created_at >= :from and created_at < :to""".formatted(ANSWERED))
			.query((rs, row) -> new Sla(
					BreachRate.of(rs.getLong("response_eligible"), rs.getLong("response_breached")),
					BreachRate.of(rs.getLong("resolution_eligible"), rs.getLong("resolution_breached"))))
			.single();
	}

	/** Only the customer of a ticket can escalate it, so an event with an actor is a customer's. */
	Escalations escalations(ReportPeriod period) {
		return in(period, """
				select count(*) filter (where actor_id is not null) as by_customers,
				  count(*) filter (where actor_id is null) as by_system
				from ticket_events where type = 'ESCALATED' and created_at >= :from and created_at < :to""")
			.query((rs, row) -> new Escalations(rs.getLong("by_customers"), rs.getLong("by_system")))
			.single();
	}

	CurrentTickets current() {
		return jdbc.sql("""
				select count(*) as active,
				  count(*) filter (where assignee_id is null) as unassigned,
				  count(*) filter (where first_response_breached or resolution_breached) as breached
				from tickets where %s""".formatted(ACTIVE))
			.query((rs, row) -> new CurrentTickets(rs.getLong("active"), rs.getLong("unassigned"),
					rs.getLong("breached")))
			.single();
	}

	/** A ticket counts for the person who has it now. The left join keeps people without tickets in the list. */
	List<AgentWork> agents(ReportPeriod period) {
		return in(period, """
				select u.id, u.full_name,
				  count(*) filter (where t.status = 'OPEN') as open,
				  count(*) filter (where t.status = 'IN_PROGRESS') as in_progress,
				  count(*) filter (where t.status = 'WAITING_ON_CUSTOMER') as waiting,
				  count(t.resolved_at) as resolved,
				  coalesce(round(avg(extract(epoch from t.resolved_at - t.created_at) / 60), 1), 0) as average
				from users u
				left join tickets t on t.assignee_id = u.id
				  and (t.%s or (t.resolved_at >= :from and t.resolved_at < :to))
				where u.active and u.role in ('AGENT', 'ADMIN')
				group by u.id
				order by lower(u.full_name), u.id""".formatted(ACTIVE))
			.query((rs, row) -> new AgentWork(rs.getLong("id"), rs.getString("full_name"), rs.getLong("open"),
					rs.getLong("in_progress"), rs.getLong("waiting"), rs.getLong("resolved"), rs.getDouble("average")))
			.list();
	}

	/** @return by the start of the day or week in UTC. Those in which nothing happened are missing */
	Map<Instant, Changes> changes(ReportPeriod period, TrendInterval interval) {
		Map<Instant, Changes> changes = new HashMap<>();
		in(period, """
				select date_trunc(:interval, at, 'UTC') as bucket,
				  count(*) filter (where what = 'created') as created,
				  count(*) filter (where what = 'resolved') as resolved,
				  count(*) filter (where what = 'cancelled') as cancelled
				from (
				  select 'created' as what, created_at as at from tickets
				  where created_at >= :from and created_at < :to
				  union all
				  select 'resolved', resolved_at from tickets
				  where resolved_at >= :from and resolved_at < :to
				  union all
				  select 'cancelled', closed_at from tickets
				  where closed_at >= :from and closed_at < :to and resolved_at is null) as happened
				group by bucket""")
			.param("interval", interval.text())
			.query(rs -> {
				changes.put(rs.getObject("bucket", OffsetDateTime.class).toInstant(),
						new Changes(rs.getLong("created"), rs.getLong("resolved"), rs.getLong("cancelled")));
			});
		return changes;
	}

	record Changes(long created, long resolved, long cancelled) {

		static final Changes NONE = new Changes(0, 0, 0);

	}

	private JdbcClient.StatementSpec in(ReportPeriod period, String sql) {
		return jdbc.sql(sql).param("from", utc(period.from())).param("to", utc(period.to()));
	}

	/** The PostgreSQL driver doesn't take an {@link Instant}. */
	private static OffsetDateTime utc(Instant instant) {
		return instant.atOffset(ZoneOffset.UTC);
	}

}
