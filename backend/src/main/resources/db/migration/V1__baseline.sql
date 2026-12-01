-- Baseline for the whole database. Later migrations add the tables.

-- pgvector adds the "vector" column type and similarity operators (for example <=>).
-- The AI features store 768-dimensional embeddings for tickets and knowledge-base text.
CREATE EXTENSION IF NOT EXISTS vector;

-- Tables written by the Python AI service live in their own schema, separate from
-- the business tables in "public". Flyway still creates and migrates them, so the
-- database has a single migration history.
CREATE SCHEMA IF NOT EXISTS ai;
