-- Long-lived refresh tokens that keep a user signed in. Only a SHA-256 hash of each token is
-- stored, so a copy of this table cannot be used to sign in.
--
-- Every login starts a new "family". Each refresh revokes the presented token (ROTATED), creates
-- the next one in the same family and links them through replaced_by_id. If a rotated token is
-- presented again later, someone kept a copy, so the whole family is revoked.

CREATE TABLE refresh_tokens (
    id             bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id        bigint      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    -- Lowercase hex of SHA-256(raw token): always 64 characters.
    token_hash     varchar(64) NOT NULL,
    family_id      uuid        NOT NULL,
    expires_at     timestamptz NOT NULL,
    revoked_at     timestamptz,
    revoke_reason  varchar(20),
    -- The token that replaced this one when it was rotated. Kept as a trail for investigating
    -- reuse; when the cleanup job deletes the newer token, the link is simply dropped.
    replaced_by_id bigint      REFERENCES refresh_tokens (id) ON DELETE SET NULL,
    created_at     timestamptz NOT NULL,
    last_used_at   timestamptz,

    -- Also the index for the lookup on every refresh.
    CONSTRAINT refresh_tokens_token_hash_key UNIQUE (token_hash),
    CONSTRAINT refresh_tokens_token_hash_check CHECK (token_hash ~ '^[0-9a-f]{64}$'),
    CONSTRAINT refresh_tokens_revoke_reason_check
        CHECK (revoke_reason IN ('ROTATED', 'LOGOUT', 'REUSE_DETECTED', 'USER_DISABLED')),
    -- A token is either active (no time, no reason) or revoked (both).
    CONSTRAINT refresh_tokens_revoked_check CHECK ((revoked_at IS NULL) = (revoke_reason IS NULL))
);

-- Revoking a whole family (logout, reuse detected, disabled user).
CREATE INDEX refresh_tokens_family_id_idx ON refresh_tokens (family_id);
-- PostgreSQL does not index foreign keys by itself. Without these, deleting a user (cascade) or
-- a token (SET NULL on replaced_by_id) would scan the whole table for every deleted row.
CREATE INDEX refresh_tokens_user_id_idx ON refresh_tokens (user_id);
CREATE INDEX refresh_tokens_replaced_by_id_idx ON refresh_tokens (replaced_by_id);
-- The daily cleanup deletes by expiry time.
CREATE INDEX refresh_tokens_expires_at_idx ON refresh_tokens (expires_at);
