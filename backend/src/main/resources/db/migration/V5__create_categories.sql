-- What a ticket is about. Admins manage the list; customers pick one when they raise a ticket, and
-- the AI classifier later reads each description to suggest a category for new tickets.

CREATE TABLE categories (
    id          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    name        varchar(60)  NOT NULL,
    -- Empty when there is nothing to say; never NULL, so readers don't need two "no text" cases.
    description varchar(500) NOT NULL DEFAULT '',
    -- Inactive categories can't be chosen for new tickets but stay on the tickets that use them.
    active      boolean      NOT NULL DEFAULT true,
    created_at  timestamptz  NOT NULL,
    updated_at  timestamptz  NOT NULL,

    -- The application trims names before saving; the database refuses anything else, so the
    -- unique index below can't be fooled by a trailing space.
    CONSTRAINT categories_name_check CHECK (name = btrim(name) AND name <> ''),
    CONSTRAINT categories_description_check CHECK (description = btrim(description))
);

-- "Billing" and "billing" are the same category.
CREATE UNIQUE INDEX categories_name_lower_key ON categories (lower(name));

INSERT INTO categories (name, description, created_at, updated_at) VALUES
    ('General', 'Questions that fit no other category, or when you are not sure where a request belongs.', now(), now()),
    ('Billing / Fees', 'Tuition and other fees, payments, receipts, refunds, scholarships and fee deadlines.', now(), now()),
    ('Technical', 'Websites, apps, email, Wi-Fi, printers and other IT problems that are not about your own account.', now(), now()),
    ('Academics', 'Courses, timetables, exams, grades, assignments, certificates and transcripts.', now(), now()),
    ('Facilities', 'Classrooms, labs, library, hostel, transport, cleaning and repairs on campus.', now(), now()),
    ('Account', 'Your own account: signing in, passwords, profile details and access rights.', now(), now());
