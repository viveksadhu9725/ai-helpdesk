# Decisions

Short records of the technical decisions I make on this project: what I chose, why, and what I gave up. Newest at the bottom.

Template:

```
## D<n>: <title> (<YYYY-MM-DD>, task H-0xx)
- Context: <the problem>
- Decision: <what I chose>
- Why: <reasons>
- Trade-offs / alternatives: <what I gave up, what else I considered>
```

---

## D1: Monorepo (2026-11-30, task H-001)
- Context: the system has three parts (Spring Boot backend, FastAPI AI service, React frontend) that change together, for example when an API contract changes.
- Decision: I keep everything in one repository with `backend/`, `ai-service/` and `frontend/` folders, shared docs at the root.
- Why: one place to see the whole project, one issue tracker and milestone plan, one history of contributions, and cross-cutting changes land in a single PR. CI uses path filters so each job only runs when its folder changes.
- Trade-offs / alternatives: separate repos per service would give independent versioning and smaller clones, but would split the history and require coordinating PRs across repos. Not worth it for a solo project with three tightly coupled parts.

## D2: Flyway owns the whole schema, Hibernate only validates (2026-12-01, task H-003)
- Context: the database is shared by the Spring Boot backend and the Python AI service, which writes to its own `ai` schema. Something has to create and change the tables.
- Decision: every table, extension and schema, including the `ai` schema, is created by Flyway migrations in `backend/src/main/resources/db/migration`. Hibernate runs with `ddl-auto=validate`: it checks that the entities match the tables and refuses to start if they don't, but never changes the schema itself.
- Why: one migration tool means one ordered, versioned history of the database that is reviewed in PRs and applied the same way locally, in tests and in production. `validate` catches a missing migration at startup instead of at the first failing query.
- Trade-offs / alternatives: `ddl-auto=update` is faster to start with but cannot rename or drop safely and leaves no history. Letting the Python service run its own migrations (Alembic) would mean two tools racing over one database. The cost of my choice is that the Python side must wait for a backend migration before it can use a new table.

## D3: Error responses are ProblemDetail plus a `code` (2026-12-01, task H-003)
- Context: the React app and API clients need errors they can handle in code, and the API must never leak stack traces or internal messages.
- Decision: every error is an RFC 9457 `ProblemDetail` (`status`, `title`, `detail`, `instance`) with an extra `code` property from the `ErrorCode` enum, and for validation failures an `errors` list of `{field, message}`. One `@RestControllerAdvice` (`GlobalExceptionHandler`) builds them. It extends Spring's `ResponseEntityExceptionHandler`, so Spring's own errors (unknown URL, wrong method, bad JSON) keep their correct status and get a `code` derived from it. Business errors are subclasses of `ApiException`, whose `ErrorCode` also fixes the HTTP status. Anything unexpected becomes `500 INTERNAL_ERROR` with a generic message, and the real exception is logged.
- Why: ProblemDetail is a standard that Spring supports out of the box, so I don't invent my own error format. The `code` is stable for clients even if I reword a message.
- Trade-offs / alternatives: I added one code beyond my original list, `BAD_REQUEST`, for client errors that have no better code (for example `405 Method Not Allowed`), so every error response has a `code`. Controllers do not use `@Validated`: Spring MVC validates `@RequestParam`/`@PathVariable` constraints itself and reports them as `HandlerMethodValidationException`, which I map to `VALIDATION_FAILED`. `@Validated` on a controller switches to proxy-based validation that throws a different exception and would end up as a 500.

## D4: The backend JVM runs in UTC (2026-12-01, task H-003)
- Context: the PostgreSQL JDBC driver sends the JVM's time zone to the server when it connects. On a Windows machine in India, Java reports the old zone name `Asia/Calcutta`. PostgreSQL images based on Debian trixie (for example `postgres:latest`) no longer ship that alias and reject the login with `invalid value for parameter "TimeZone"`.
- Decision: `HelpdeskApplication.main` sets the default time zone to UTC before Spring starts, and the test JVM gets `-Duser.timezone=UTC` through the Surefire `argLine`. Hibernate also reads and writes timestamps in UTC (`hibernate.jdbc.time_zone`), and the code takes time from an injected UTC `Clock`.
- Why: the app stores `timestamptz` in UTC anyway, so a UTC JVM removes a whole class of "works on my machine" time bugs. It also makes the app independent of the database image's OS version.
- Trade-offs / alternatives: setting `TZ=UTC` only in Docker would not help local runs or tests on Windows. Formatting times in the user's local zone is the frontend's job.

## D5: Pinned database image and shared Testcontainers setup (2026-12-01, task H-003)
- Context: integration tests should run against the same database as development, and local, test and CI databases must not drift apart.
- Decision: compose and the tests use the exact tag `pgvector/pgvector:0.8.7-pg17` (bookworm based). Integration tests are marked with one annotation, `@IntegrationTest` (`@SpringBootTest`, MockMvc, the `test` profile and the Testcontainers configuration). Because every integration test uses the same configuration, Spring's test context cache gives them one shared application context and one PostgreSQL container. Spring Boot stays on the 4.0.x line (4.0.10), with springdoc-openapi 3.0.3, the springdoc line built for Boot 4.0.
- Why: a moving tag like `pg17` can change the pgvector version (or the OS) under me between two runs. Starting one container per test class would make the suite much slower as it grows.
- Trade-offs / alternatives: I have to bump the tag by hand to get pgvector updates. Newer Boot lines (4.1, 4.2) exist; I stay on 4.0 for now and will move up in a dedicated task, together with the matching springdoc line.
