-- What people are told about tickets. The message holds no text from a ticket or a comment, only names
-- and the ticket number: people keep their notifications after they lose access to a ticket.

CREATE TABLE notifications (
    id         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id    bigint       NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    ticket_id  bigint REFERENCES tickets (id) ON DELETE CASCADE,
    type       varchar(30)  NOT NULL,
    message    varchar(300) NOT NULL,
    read_at    timestamptz,
    -- When it happened, not when this row was written. Part of the key below.
    created_at timestamptz  NOT NULL,

    CONSTRAINT notifications_message_check CHECK (btrim(message) <> ''),
    CONSTRAINT notifications_type_check CHECK (type IN (
        -- For the customer of the ticket.
        'TICKET_RESOLVED', 'TICKET_AUTO_CLOSED', 'TICKET_CLOSED', 'TICKET_WAITING', 'TEAM_REPLIED',
        'TICKET_IN_PROGRESS', 'AGENT_ASSIGNED', 'PRIORITY_RAISED',
        -- For the team.
        'ASSIGNED_TO_YOU', 'CUSTOMER_ESCALATED', 'DEADLINE_MISSED', 'TICKET_REOPENED', 'CUSTOMER_REPLIED',
        'INTERNAL_NOTE')),
    -- Telling somebody the same thing twice does nothing, so it is safe to try again.
    CONSTRAINT notifications_fact_key UNIQUE (user_id, ticket_id, type, created_at)
);

-- The unread count, which every open browser tab asks for twice a minute, and the list of unread ones,
-- newest first.
CREATE INDEX notifications_user_id_read_at_created_at_idx
    ON notifications (user_id, read_at, created_at DESC, id DESC);
