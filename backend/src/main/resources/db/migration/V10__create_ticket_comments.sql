-- The conversation on a ticket: public messages between the customer and the team, and internal
-- notes that only the team can read.

CREATE TABLE ticket_comments (
    id          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    ticket_id   bigint        NOT NULL REFERENCES tickets (id) ON DELETE CASCADE,
    author_id   bigint        NOT NULL REFERENCES users (id) ON DELETE RESTRICT,
    -- The author's role when they wrote the comment. Roles change, but a message from the team stays
    -- a message from the team. It also lets this table check who wrote an internal note: a check
    -- constraint can't look into the users table.
    author_role varchar(20)   NOT NULL,
    body        varchar(5000) NOT NULL,
    internal    boolean       NOT NULL DEFAULT false,
    -- AI_ASSISTED: an agent sent a reply that was suggested to them.
    source      varchar(20)   NOT NULL DEFAULT 'HUMAN',
    created_at  timestamptz   NOT NULL,

    -- The application trims the text before saving. PostgreSQL itself refuses null characters.
    CONSTRAINT ticket_comments_body_check CHECK (body <> '' AND body = btrim(body, E' \t\r\n')),
    CONSTRAINT ticket_comments_author_role_check CHECK (author_role IN ('CUSTOMER', 'AGENT', 'ADMIN')),
    CONSTRAINT ticket_comments_source_check CHECK (source IN ('HUMAN', 'AI_ASSISTED')),
    CONSTRAINT ticket_comments_internal_check CHECK (NOT internal OR author_role <> 'CUSTOMER')
);

-- One ticket's conversation, oldest first. Also finds the comments to count for a page of tickets.
CREATE INDEX ticket_comments_ticket_id_created_at_idx ON ticket_comments (ticket_id, created_at, id);
