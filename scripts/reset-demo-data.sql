-- Empty the public demo so the application can fill it again.
--
-- How to use it (docs/DEPLOYMENT.md, part E has the screens):
--   1. run this whole file in the database provider's SQL editor, or with psql;
--   2. restart the web service.
-- On that start the application creates the first admin again from ADMIN_EMAIL and
-- ADMIN_PASSWORD, and the demo profile fills the institute again from the three DEMO_*
-- passwords. Those five settings must still be set on the service, or it comes back empty.
--
-- There is deliberately no endpoint, no flag and no scheduled job for this. A visitor must have
-- no way to set it off, not even by accident, and the only people who can run this are the ones
-- who can already sign in to the database. It costs me two clicks a few times a year, which is
-- the right price for something this destructive.
--
-- It never touches flyway_schema_history, so no migration is ever applied twice, and it changes
-- no table, column or index: afterwards the database is a migrated database with nothing in it.
--
-- What it leaves: the categories and the response-time policies, which the migrations create.
-- If an admin changed a policy's minutes during the demo, those minutes stay; the new demo
-- tickets are then measured against them, which is odd but not broken.
--
-- IT DELETES EVERY ACCOUNT, TICKET AND COMMENT, including mine, and cannot be undone.
-- Run it against the demo and nothing else.

BEGIN;

-- Everything people and the application wrote. One statement, because TRUNCATE takes all the
-- tables together and so does not care about the foreign keys between them, and because any
-- table that points at one of these is in the list. RESTART IDENTITY puts the id counters back,
-- so the first ticket of the new demo is HD-1001 again, as it was on the very first day.
--
-- The knowledge base is in the list because a document records the admin who uploaded it, so
-- emptying users without it is refused outright - PostgreSQL will not truncate a table something
-- else points at unless that something is going too. ai.kb_chunks is named for the same reason
-- and not because of its ON DELETE CASCADE: a cascade is for DELETE, and TRUNCATE does not run
-- it.
TRUNCATE TABLE
    notifications,
    ticket_events,
    ticket_comments,
    tickets,
    refresh_tokens,
    ai.kb_chunks,
    kb_documents,
    users,
    app_settings
    RESTART IDENTITY;

-- Categories are not demo data: the migrations create them, and the demo tickets ask for them
-- by name. An admin cannot delete one but can switch one off, and the demo cannot be built on a
-- category that is switched off, so they all go back on here.
--
-- A category an admin added during the demo is left alone on purpose. It does no harm, and
-- removing it would mean this file having to know which categories the migrations created -
-- a list that would quietly go out of date the first time a migration adds one.
--
-- A category an admin RENAMED is the one case this does not put right: the demo tickets name
-- their category, so those tickets come back without one (the column allows it) rather than
-- failing the restart. Rename it back by hand if the demo looks thin.
UPDATE categories SET active = true, updated_at = now() WHERE NOT active;

COMMIT;
