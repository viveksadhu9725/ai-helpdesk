-- Support tickets. The table already has the columns that the status workflow, SLA breach detection,
-- duplicate marking and AI classification will fill, so those features don't have to change it.

CREATE TABLE tickets (
    -- Starts at 1001 so that the first ticket number looks like a ticket number (HD-1001).
    id                       bigint GENERATED ALWAYS AS IDENTITY (START WITH 1001) PRIMARY KEY,
    -- What people say and write: "HD-1042". Computed by the database from the id, so a ticket can
    -- never be without a number, and nobody can set or change one by hand.
    number                   varchar(30)   NOT NULL GENERATED ALWAYS AS ('HD-' || id::text) STORED,
    title                    varchar(150)  NOT NULL,
    description              varchar(5000) NOT NULL,
    status                   varchar(20)   NOT NULL DEFAULT 'OPEN',
    priority                 varchar(10)   NOT NULL DEFAULT 'MEDIUM',
    -- A category in use can't be deleted; the application deactivates it instead.
    category_id              bigint REFERENCES categories (id) ON DELETE RESTRICT,
    -- Users are deactivated, never deleted, so the plain references to users are enough.
    customer_id              bigint        NOT NULL REFERENCES users (id),
    assignee_id              bigint REFERENCES users (id),

    -- Both deadlines are set when the ticket is created, from the SLA policy of its priority.
    first_response_due_at    timestamptz   NOT NULL,
    resolution_due_at        timestamptz   NOT NULL,
    first_responded_at       timestamptz,
    resolved_at              timestamptz,
    closed_at                timestamptz,
    first_response_breached  boolean       NOT NULL DEFAULT false,
    resolution_breached      boolean       NOT NULL DEFAULT false,
    escalated_at             timestamptz,
    escalation_reason        varchar(500),

    -- What the classifier suggests. Kept apart from the real category and priority, which only
    -- change when the suggestion is accepted.
    ai_suggested_category_id bigint REFERENCES categories (id) ON DELETE RESTRICT,
    ai_suggested_priority    varchar(10),
    ai_confidence            numeric(4, 3),
    ai_classified_at         timestamptz,
    ai_suggestion_status     varchar(10)   NOT NULL DEFAULT 'NONE',

    duplicate_of_id          bigint REFERENCES tickets (id),
    -- Optimistic locking: an update that was based on an older version is refused.
    version                  bigint        NOT NULL DEFAULT 0,
    created_at               timestamptz   NOT NULL,
    updated_at               timestamptz   NOT NULL,

    CONSTRAINT tickets_number_key UNIQUE (number),
    -- The application trims both texts before saving. The column types set the maximum lengths.
    CONSTRAINT tickets_title_check CHECK (char_length(title) >= 5 AND title = btrim(title)),
    CONSTRAINT tickets_description_check
        CHECK (char_length(description) >= 10 AND description = btrim(description)),
    CONSTRAINT tickets_status_check
        CHECK (status IN ('OPEN', 'IN_PROGRESS', 'WAITING_ON_CUSTOMER', 'RESOLVED', 'CLOSED')),
    CONSTRAINT tickets_priority_check CHECK (priority IN ('LOW', 'MEDIUM', 'HIGH', 'URGENT')),
    CONSTRAINT tickets_ai_suggested_priority_check
        CHECK (ai_suggested_priority IN ('LOW', 'MEDIUM', 'HIGH', 'URGENT')),
    CONSTRAINT tickets_ai_confidence_check CHECK (ai_confidence BETWEEN 0 AND 1),
    CONSTRAINT tickets_ai_suggestion_status_check
        CHECK (ai_suggestion_status IN ('NONE', 'PENDING', 'SUGGESTED', 'ACCEPTED', 'REJECTED', 'FAILED')),
    CONSTRAINT tickets_not_own_duplicate_check CHECK (duplicate_of_id <> id)
);

-- "My tickets, newest first": finds one customer's tickets already in list order.
CREATE INDEX tickets_customer_id_created_at_idx ON tickets (customer_id, created_at DESC, id DESC);
-- The agents' list of all tickets, newest first. The id is the tie-breaker every list sorts by.
CREATE INDEX tickets_created_at_idx ON tickets (created_at DESC, id DESC);
CREATE INDEX tickets_status_idx ON tickets (status);
CREATE INDEX tickets_assignee_id_idx ON tickets (assignee_id);
-- Deleting a category looks for tickets that use it, as their category or as a suggestion.
CREATE INDEX tickets_category_id_idx ON tickets (category_id);
CREATE INDEX tickets_ai_suggested_category_id_idx ON tickets (ai_suggested_category_id)
    WHERE ai_suggested_category_id IS NOT NULL;
