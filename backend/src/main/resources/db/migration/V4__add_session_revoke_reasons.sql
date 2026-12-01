-- Two more reasons why a refresh token can be revoked:
--   ROLE_CHANGED      an admin changed the user's role, so every session of that user ends;
--   PASSWORD_CHANGED  the user changed their password, so their other sessions end.
-- The table is small, so checking the existing rows while the constraint is added is instant.

ALTER TABLE refresh_tokens DROP CONSTRAINT refresh_tokens_revoke_reason_check;

ALTER TABLE refresh_tokens ADD CONSTRAINT refresh_tokens_revoke_reason_check
    CHECK (revoke_reason IN ('ROTATED', 'LOGOUT', 'REUSE_DETECTED', 'USER_DISABLED', 'ROLE_CHANGED',
                             'PASSWORD_CHANGED'));
