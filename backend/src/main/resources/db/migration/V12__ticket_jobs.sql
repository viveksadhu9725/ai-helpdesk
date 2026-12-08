-- For the jobs that mark missed deadlines and close resolved tickets.

-- The application writes comments of its own, for example why it closed a ticket. They have no author.
ALTER TABLE ticket_comments
    ALTER COLUMN author_id DROP NOT NULL,
    ALTER COLUMN author_role DROP NOT NULL,
    DROP CONSTRAINT ticket_comments_source_check,
    ADD CONSTRAINT ticket_comments_source_check CHECK (source IN ('HUMAN', 'AI_ASSISTED', 'SYSTEM')),
    ADD CONSTRAINT ticket_comments_author_check
        CHECK ((source = 'SYSTEM') = (author_id IS NULL) AND (author_id IS NULL) = (author_role IS NULL));

-- The search for missed deadlines runs every minute and goes through the tickets by id. This holds
-- only the tickets it has to look at, so it stays small however many finished tickets there are. I
-- tried indexes on the two due times first: PostgreSQL ignored them and read the whole table, because
-- the search asks for one deadline or the other, in the order of the id.
CREATE INDEX tickets_active_idx ON tickets (id)
    WHERE status IN ('OPEN', 'IN_PROGRESS', 'WAITING_ON_CUSTOMER');
