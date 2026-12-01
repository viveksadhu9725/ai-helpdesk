-- Everyone who can sign in: customers, support agents and admins.

CREATE TABLE users (
    id            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    -- 254 characters is the longest address that can actually be delivered.
    email         varchar(254) NOT NULL,
    -- A BCrypt hash is 60 characters; the extra room allows a stronger algorithm later.
    password_hash varchar(100) NOT NULL,
    full_name     varchar(100) NOT NULL,
    role          varchar(20)  NOT NULL,
    active        boolean      NOT NULL DEFAULT true,
    last_login_at timestamptz,
    created_at    timestamptz  NOT NULL,
    updated_at    timestamptz  NOT NULL,

    CONSTRAINT users_email_key UNIQUE (email),
    -- The application normalizes every email (trim + lowercase) before saving it. The database
    -- refuses anything else, so "Asha@x.com" and "asha@x.com" can never be two accounts, and the
    -- plain unique constraint above is enough to make emails unique regardless of case.
    CONSTRAINT users_email_normalized_check CHECK (email = lower(btrim(email)) AND email <> ''),
    CONSTRAINT users_full_name_check CHECK (btrim(full_name) <> ''),
    CONSTRAINT users_role_check CHECK (role IN ('CUSTOMER', 'AGENT', 'ADMIN'))
);

-- Startup and the user admin screens ask "how many active admins are there?" (the last active
-- admin must never be removed). A partial index holds only active users, so it stays small.
CREATE INDEX users_active_role_idx ON users (role) WHERE active;
