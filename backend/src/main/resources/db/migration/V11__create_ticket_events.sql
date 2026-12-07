-- The history of a ticket: one row for everything that happened to it. Rows are only ever added.
-- Tickets from before this migration have no events for what happened to them until now.

CREATE TABLE ticket_events (
    id         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    ticket_id  bigint      NOT NULL REFERENCES tickets (id) ON DELETE CASCADE,
    -- NULL means the system did it. RESTRICT, because SET NULL would blame the system for what a
    -- deleted person did. Users are disabled, not deleted.
    actor_id   bigint REFERENCES users (id) ON DELETE RESTRICT,
    -- The actor's role at the time, like ticket_comments.author_role.
    actor_role varchar(20),
    type       varchar(30) NOT NULL,
    old_value  varchar(200),
    new_value  varchar(200),
    created_at timestamptz NOT NULL,

    CONSTRAINT ticket_events_actor_role_check CHECK (actor_role IN ('CUSTOMER', 'AGENT', 'ADMIN')),
    CONSTRAINT ticket_events_actor_check CHECK ((actor_id IS NULL) = (actor_role IS NULL)),
    CONSTRAINT ticket_events_type_check CHECK (type IN (
        'CREATED', 'STATUS_CHANGED', 'ASSIGNED', 'PRIORITY_CHANGED', 'CATEGORY_CHANGED', 'FIELDS_CHANGED',
        'COMMENTED', 'ESCALATED',
        -- For features that don't exist yet.
        'SLA_BREACHED', 'AI_CLASSIFIED', 'AI_SUGGESTION_ACCEPTED', 'MARKED_DUPLICATE'))
);

-- One ticket's history, oldest first.
CREATE INDEX ticket_events_ticket_id_created_at_idx ON ticket_events (ticket_id, created_at, id);
