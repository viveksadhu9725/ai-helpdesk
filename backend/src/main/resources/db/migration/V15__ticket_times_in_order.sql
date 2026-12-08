-- Nothing can happen to a ticket before it exists.
--
-- The application never wrote such a row. I did, by hand: to try out the job that closes resolved tickets, I
-- moved resolved_at some days back with an UPDATE, as the development guide said, but left created_at as it
-- was. Those tickets were "resolved" before they were created. The reports then showed negative resolution
-- times and a wrong backlog, and nothing complained.

-- The history still knows what really happened, because the UPDATE did not touch it. Tickets without a
-- history (from before migration V11) get the closest possible time, the moment they were created.
UPDATE tickets t
SET first_responded_at = coalesce(
        (SELECT min(e.created_at) FROM ticket_events e
         WHERE e.ticket_id = t.id AND e.created_at >= t.created_at AND e.actor_role IN ('AGENT', 'ADMIN')
           AND (e.type = 'STATUS_CHANGED' OR (e.type = 'COMMENTED' AND e.new_value = 'PUBLIC'))),
        t.created_at)
WHERE t.first_responded_at < t.created_at;

UPDATE tickets t
SET resolved_at = coalesce(
        (SELECT max(e.created_at) FROM ticket_events e
         WHERE e.ticket_id = t.id AND e.created_at >= t.created_at
           AND e.type = 'STATUS_CHANGED' AND e.new_value = 'RESOLVED'),
        t.created_at)
WHERE t.resolved_at < t.created_at;

UPDATE tickets t
SET closed_at = coalesce(
        (SELECT max(e.created_at) FROM ticket_events e
         WHERE e.ticket_id = t.id AND e.created_at >= t.created_at
           AND e.type = 'STATUS_CHANGED' AND e.new_value = 'CLOSED'),
        t.created_at)
WHERE t.closed_at < t.created_at;

-- From now on the database refuses such a row, whoever writes it. An empty time passes.
ALTER TABLE tickets
    ADD CONSTRAINT tickets_first_responded_at_check CHECK (first_responded_at >= created_at),
    ADD CONSTRAINT tickets_resolved_at_check CHECK (resolved_at >= created_at),
    ADD CONSTRAINT tickets_closed_at_check CHECK (closed_at >= created_at);
