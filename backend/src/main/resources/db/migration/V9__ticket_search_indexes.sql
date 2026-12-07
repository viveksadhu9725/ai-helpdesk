-- Indexes for the filters and the text search of the ticket list. Each one serves a query the
-- list really runs; every list is sorted newest first unless the client asks for something else.

-- Trigrams are the pieces of three letters a text consists of ("receipt" has "rec", "ece", "cei",
-- ...). An index on them finds text anywhere in a column, also inside words.
CREATE EXTENSION IF NOT EXISTS pg_trgm;

-- q=receipt: title ILIKE '%receipt%' OR description ILIKE '%receipt%'.
-- A search for only one or two letters has no trigram to look up and reads the tickets one by one.
CREATE INDEX tickets_text_search_idx ON tickets USING gin (title gin_trgm_ops, description gin_trgm_ops);

-- q=HD-104: number LIKE 'HD-104%'. The unique index on number is sorted by the rules of the
-- database's language, which LIKE can't use; varchar_pattern_ops sorts character by character.
-- Without this index, a search for a number could not use the text index either, because the
-- three conditions are joined with OR and each of them needs an index.
CREATE INDEX tickets_number_prefix_idx ON tickets (number varchar_pattern_ops);

-- status=OPEN: finds the tickets of one status already in list order, so a page reads 20 entries
-- and sorts nothing. Also serves everything the old index on status alone did.
CREATE INDEX tickets_status_created_at_idx ON tickets (status, created_at DESC, id DESC);
DROP INDEX tickets_status_idx;

-- assigneeId=3 ("my queue"), in list order, and the count of unassigned tickets. Not limited to
-- open tickets: an agent's history is listed with the same filter. Replaces the old one as well.
CREATE INDEX tickets_assignee_id_created_at_idx ON tickets (assignee_id, created_at DESC, id DESC);
DROP INDEX tickets_assignee_id_idx;

-- breached=true, in list order. Missed deadlines should be rare, so this index stays tiny.
CREATE INDEX tickets_breached_idx ON tickets (created_at DESC, id DESC)
    WHERE first_response_breached OR resolution_breached;
