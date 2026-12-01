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
- Decision: compose and the tests use the exact tag `pgvector/pgvector:0.8.7-pg17` (bookworm based). Integration tests are marked with one annotation, `@IntegrationTest` (`@SpringBootTest`, MockMvc, the `test` profile and the Testcontainers configuration). Because every integration test uses the same configuration, Spring's test context cache gives them one shared application context and one PostgreSQL container. Spring Boot is on the 4.2.x line (4.2.0), with springdoc-openapi 3.2.1, the springdoc line built for Boot 4.2 (see the update below).
- Why: a moving tag like `pg17` can change the pgvector version (or the OS) under me between two runs. Starting one container per test class would make the suite much slower as it grows.
- Trade-offs / alternatives: I have to bump the tag by hand to get pgvector updates. I first stayed on Boot 4.0 (4.0.10 with springdoc 3.0.3) and planned to move up in a dedicated task, together with the matching springdoc line.
- Update (2026-12-01, task H-004b): I moved the backend from Boot 4.0.10 to 4.2.0 and springdoc from 3.0.3 to 3.2.1.
  - Why now: the 4.0 line is close to the end of its open-source support, and the codebase is still tiny, so an upgrade costs almost nothing today and more with every feature. Dependabot proposed the same jump; I did it on my own branch so I could read the release notes and prove it with a real run, not only with CI.
  - What I checked: the Boot 4.1 and 4.2 upgrade notes and the Flyway 12 release notes. Nothing the backend uses was removed or renamed. The tests don't use `TestRestTemplate` (deprecated in 4.2). The one visible default change is that Tomcat now sends relative redirects (`Location: /swagger-ui/index.html`), which browsers and proxies handle fine, so I kept it. springdoc 3.2.1 is the first 3.2.x release built against Boot 4.2.0 (3.2.0 was built on 4.1.2), and it brings a swagger-ui with fixed DOMPurify advisories.
  - Spring AI: the MCP server starter is needed later. Spring AI 2.1.0 (GA, 2026-11-20) is built against Boot 4.2.0, while the 2.0.x line (latest 2.0.3) is built against Boot 4.1. So the MCP work will use Spring AI 2.1.x, not 2.0.x.
  - Result: all tests pass. On a real local run the health check is UP, the OpenAPI JSON and Swagger UI load, and Flyway validated the existing V1 migration without re-running it.

## D6: CI with one aggregate required check (2026-12-01, task H-004)
- Context: the repository will hold three parts (backend, AI service, frontend), each with its own CI job. Branch protection has to name the checks that must pass, and a job skipped by a path filter never reports a status, so a PR that waits on it can never be merged.
- Decision: one workflow, `.github/workflows/ci.yml`. A `changes` job uses `dorny/paths-filter` to decide which parts a PR touches, and each part's job runs only when its folder (or the workflow itself) changed. On `main` every job always runs. A final `ci-ok` job runs with `if: always()`, needs every other job, and fails if any of them failed or was cancelled; skipped counts as fine. `ci-ok` is the only required status check. Every third-party action is pinned to a full commit SHA with the version in a comment, and Dependabot keeps those pins up to date.
- Why: with a single aggregate check, adding the AI service and frontend jobs later only means adding them to `ci-ok`'s `needs`, and branch protection never has to change. Path filters keep a docs-only PR fast. Running everything on `main` means the badge always reflects a full build of the merged code. A tag such as `v7` can be moved to point at different code; a commit SHA cannot, which protects the pipeline from a compromised or changed action.
- Trade-offs / alternatives: listing each job as a required check is simpler at first but breaks as soon as a job is skipped or renamed. Path filters can miss a dependency between folders; I include `docker-compose.yml` and the workflow files in the backend filter, and `main` runs everything as a safety net. SHA pins are harder to read, which is why each one carries its version comment.

## D7: Protect `main` with a repository ruleset (2026-12-01, task H-004)
- Context: `main` should only change through a pull request with green CI. I'm the only developer, so a required review is impossible (GitHub doesn't let me approve my own PR), but I still want a way out in an emergency.
- Decision: a repository ruleset (not classic branch protection) on the default branch: pull request required with 0 approvals, required status check `ci-ok` with "branch must be up to date", force-pushes and deletion blocked. The Repository admin role may bypass the rules **for pull requests only**.
- Why: with classic branch protection, "do not enforce for admins" also lets the owner push straight to `main`, so the protection would not stop my own mistakes. The ruleset's pull-request-only bypass keeps an emergency path (I can merge my own PR even if CI is broken) while a direct push to `main` is still rejected, even for me. Rulesets are also GitHub's newer mechanism, can be read back as one JSON document, and can be switched to "disabled" without deleting them.
- Trade-offs / alternatives: "up to date" means a PR must be updated (merge `main` into it) and re-tested whenever `main` moves, which costs an extra CI run. For a solo project that is cheap and guarantees that what lands on `main` was tested exactly as merged.

## D8: Audit timestamps come from the application clock (2026-12-01, task H-005)
- Context: almost every table has `created_at` and `updated_at`. Setting them by hand in each service is easy to forget, and SLA and report logic later depends on these times being right and testable.
- Decision: entities extend a `@MappedSuperclass` `AuditedEntity` whose fields carry `@CreatedDate` / `@LastModifiedDate` and are filled by Spring Data JPA auditing (`AuditingEntityListener`). `JpaAuditingConfig` enables auditing with `dateTimeProviderRef` pointing at a `DateTimeProvider` that reads the injected `Clock`. `created_at` is mapped `updatable = false`.
- Why: one source of time for the whole app (D4: UTC `Clock`), so a test can freeze or move time and assert exact timestamps. The auditing config lives in its own class, not on the main application class, so web slice tests don't need JPA.
- Trade-offs / alternatives: a database default (`DEFAULT now()`) or a trigger would also work, but the time would come from the database server and tests could not control it. Hibernate's `@CreationTimestamp` uses the JVM clock directly. Repository tests run as a `@DataJpaTest` slice (meta-annotation `@RepositoryTest`) with a movable test clock; that is a second cached Spring context with its own PostgreSQL container next to the `@IntegrationTest` one, which costs a few seconds per test run.

## D9: Emails are normalized in Java and checked by the database (2026-12-01, task H-005)
- Context: "Asha@Example.com " and "asha@example.com" must be the same account, both for sign-up (no duplicates) and for login.
- Decision: every email that enters the system goes through `EmailNormalizer.normalize` (strip surrounding whitespace, lowercase with `Locale.ROOT`); the `User` constructor calls it too. The `users` table has a check constraint `email = lower(btrim(email))` and a plain unique constraint on `email`.
- Why: because only one spelling can be stored, the ordinary unique index is enough to make emails unique regardless of case, and lookups can use it directly. The check means a bug or a manual SQL insert can never store a second spelling. `Locale.ROOT` avoids locale-dependent lowercasing (in Turkish, `I` lowercases to a dotless `ı`).
- Trade-offs / alternatives: the `citext` extension or a unique index on `lower(email)` would also work, but every query would then need to match that expression, and the stored value could still differ from what the app compares. The database's `lower()` and Java's lowercasing could disagree on rare non-ASCII characters; then the insert is rejected (a safe failure), not stored twice.

## D10: BCrypt with strength 12, and password rules that respect its 72-byte limit (2026-12-01, task H-005)
- Context: passwords must be stored so that a database leak does not reveal them, and the rules must be the same for sign-up and for the seeded admin.
- Decision: a `PasswordEncoder` bean `BCryptPasswordEncoder(12)` (`PasswordConfig`, kept apart from the HTTP security config). A `PasswordPolicy` component returns clear messages: 8 to 72 characters (counted as Unicode code points, so an emoji is one character), at least one letter and one digit (any alphabet), and at most 72 bytes in UTF-8.
- Why: BCrypt is slow on purpose and salts every hash; strength 12 takes a few hundred milliseconds per hash on a laptop, which makes guessing expensive but keeps login fast enough. The cost is stored in each hash, so it can be raised later. BCrypt only reads the first 72 bytes, and Spring Security refuses to hash longer input, so a 40-character password in Hindi or with accents could pass a character-only limit and then fail. Checking bytes gives the user a clear message instead of a server error.
- Trade-offs / alternatives: Argon2 is the newer recommendation but needs an extra library (Bouncy Castle) and more tuning; BCrypt is built into Spring Security and well understood. Spaces are allowed so people can use passphrases.

## D11: The first admin is seeded from the environment (2026-12-01, task H-005)
- Context: nobody can register as an admin, so a new installation needs a way to get the first one without editing the database by hand.
- Decision: `InitialAdminSeeder` (an `ApplicationRunner`) reads `ADMIN_EMAIL` / `ADMIN_PASSWORD` through `@ConfigurationProperties` (`helpdesk.admin.*`, `@Email` validated). On startup: if an active admin exists, it does nothing; if a value is missing, it logs one warning and the app starts; if the password breaks the password rules, startup fails with the reasons; if the email already belongs to another account, it logs a warning and leaves that account alone; otherwise it creates an active ADMIN "Administrator" with the normalized email and a BCrypt hash, and logs only the email.
- Why: the values are needed once, so later changes to them must not overwrite a real admin. A missing value should not block local development, but a weak admin password must never be accepted quietly. Promoting an existing account to admin because its email matches the setting would be a privilege escalation. `.env.example` leaves `ADMIN_PASSWORD` empty so nobody runs with a password copied from the repository. `AdminProperties.toString()` hides the password.
- Trade-offs / alternatives: a SQL seed migration would put a password hash in git and in every environment. A setup page on first launch is friendlier but is an attack surface on a fresh public deployment. A small race (two instances starting at once on an empty database) is caught by the unique email constraint: one of them fails to start and can simply be restarted.
