-- The reports count the escalations of a period. Every change of every ticket adds events, and only a few of
-- them are escalations, so this index stays small and spares the report from reading the whole history.
CREATE INDEX ticket_events_escalated_idx ON ticket_events (created_at) WHERE type = 'ESCALATED';
