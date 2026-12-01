-- Settings an admin can change without a deploy. The application knows every key, its type and
-- its default; a row exists only for a setting an admin has changed. That keeps the defaults in
-- one place (the code) and makes "is this setting changed?" a simple row lookup.

CREATE TABLE app_settings (
    key        varchar(100) PRIMARY KEY,
    -- Stored as text; the application checks the type and range before writing.
    value      text          NOT NULL,
    updated_at timestamptz   NOT NULL,
    -- Users are deactivated, not deleted, but if one is ever removed the setting stays.
    updated_by bigint REFERENCES users (id) ON DELETE SET NULL,

    -- Only keys the application understands. A new setting needs a migration that extends this list.
    CONSTRAINT app_settings_key_check CHECK (key IN ('ai.auto_apply_classification', 'ticket.auto_close_days',
                                                     'ticket.reopen_window_days'))
);
