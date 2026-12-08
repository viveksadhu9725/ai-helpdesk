package io.github.viveksadhu9725.helpdesk.ticket;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Inserts tickets straight into the table, in states the API can't create: closed, assigned,
 * breached or old ones.
 */
final class TicketRows {

	private final JdbcTemplate jdbc;

	TicketRows(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/**
	 * Due tomorrow and the day after.
	 *
	 * @param columns values for single columns; everything else gets a valid default
	 * @return the id
	 */
	long insert(long customerId, Map<String, ?> columns) {
		Map<String, Object> row = new LinkedHashMap<>(
				Map.of("title", "Wi-Fi is down", "description", "No network in the hostel since morning."));
		row.put("customer_id", customerId);
		// Not the database's now(): the clock of the Docker machine can differ from the application's.
		row.put("created_at", Timestamp.from(Instant.now()));
		row.putAll(columns);
		return jdbc.queryForObject("insert into tickets (" + String.join(", ", row.keySet())
				+ ", first_response_due_at, resolution_due_at, updated_at) overriding system value values ("
				+ String.join(", ", Collections.nCopies(row.size(), "?"))
				+ ", now() + interval '1 day', now() + interval '2 days', now()) returning id",
				Long.class, row.values().toArray());
	}

}
