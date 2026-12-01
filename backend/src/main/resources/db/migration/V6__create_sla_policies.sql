-- How quickly tickets of each priority must get a first answer and be resolved, in minutes of
-- wall-clock time. Exactly one row per priority: the priority is the primary key, and the rows
-- are seeded here and only ever updated.

CREATE TABLE sla_policies (
    priority               varchar(10) PRIMARY KEY,
    first_response_minutes integer     NOT NULL,
    resolution_minutes     integer     NOT NULL,
    updated_at             timestamptz NOT NULL,

    CONSTRAINT sla_policies_priority_check CHECK (priority IN ('LOW', 'MEDIUM', 'HIGH', 'URGENT')),
    CONSTRAINT sla_policies_first_response_check CHECK (first_response_minutes > 0),
    -- A ticket can't be resolved before anyone has answered it.
    CONSTRAINT sla_policies_order_check CHECK (first_response_minutes < resolution_minutes),
    -- 60 days. Longer targets are almost certainly a typo (minutes entered as seconds).
    CONSTRAINT sla_policies_resolution_check CHECK (resolution_minutes <= 86400)
);

INSERT INTO sla_policies (priority, first_response_minutes, resolution_minutes, updated_at) VALUES
    ('URGENT', 30, 240, now()),
    ('HIGH', 120, 1440, now()),
    ('MEDIUM', 480, 4320, now()),
    ('LOW', 1440, 7200, now());
