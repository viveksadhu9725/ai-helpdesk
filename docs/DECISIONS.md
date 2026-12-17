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
- Update (2026-12-02, task H-008): the `Clock` bean now ticks in whole microseconds (`Clock.tick(Clock.systemUTC(), 1 µs)`). PostgreSQL stores `timestamptz` with microsecond precision and rounds anything finer, so a response built from the entity showed `...467879900Z` for a value stored as `...467880Z`. Now the two are always equal.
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

## D12: Access tokens are HS256 JWTs from Spring Security's own JOSE support (2026-12-01, task H-006)
- Context: the API needs stateless authentication: a short-lived token the client sends with every request, which the server can check without a database lookup.
- Decision: I use `spring-boot-starter-security-oauth2-resource-server` (the Boot 4 name; the old `spring-boot-starter-oauth2-resource-server` is deprecated). `NimbusJwtEncoder` signs and `NimbusJwtDecoder` checks tokens with one shared secret, HMAC-SHA256. The decoder accepts **only** HS256 with our key, so `alg=none`, other algorithms and other keys are rejected. It also requires issuer `helpdesk`, a subject and an expiry, and checks expiry against the injected `Clock` with zero clock skew. Claims: `sub` (user id), `email`, `role`, `iss`, `iat`, `exp`; lifetime `JWT_ACCESS_TTL`, default 15 minutes. `JWT_SECRET` is base64 and must decode to at least 32 bytes (256 bits, the HS256 minimum); it has no default and the app refuses to start without a valid one **in every profile**, not only in prod. Tests use a fixed, public test-only key from `application-test.yml`. The `role` claim becomes a `ROLE_` authority, and method security (`@PreAuthorize`) is enabled.
- Why: the resource-server support already contains the bearer-token filter, the decoder, the validators and the authentication object, all maintained by the Spring Security team. With jjwt I would write and test my own filter, and the parsing and validation rules would be mine to get right. One shared secret is enough because this backend is the only issuer and the only reader of the tokens. Zero skew is safe for the same reason (one clock), and it makes "15 minutes" exact. Requiring the secret everywhere means a misconfigured deployment can never start with a guessable or development key, and a missing local value fails loudly with the command to generate one.
- Trade-offs / alternatives: jjwt has a friendlier API for building tokens. An RSA key pair would let other services verify tokens without the secret, which I don't need yet; switching later only changes the key setup. A token stays valid until it expires even if the user is disabled or changes role; the 15-minute lifetime bounds that, and `/auth/me` always reads the user from the database. `exp` and `sub` need explicit validators because Spring's timestamp validator skips a token that has no `exp`.

## D13: Authentication errors, account enumeration and timing (2026-12-01, task H-006)
- Context: login and sign-up answers can tell an attacker which emails have accounts, either by the message or by how long the answer takes.
- Decision: an unknown email and a wrong password both get `401 UNAUTHORIZED` "Invalid email or password". For an unknown email the service still runs one BCrypt check against a dummy hash (a real BCrypt hash of a random value, made at startup with the same strength), so both cases take about the same time. A disabled account gets `403 FORBIDDEN` "This account is disabled", but only **after** the right password. Sign-up with an existing email gets `409 CONFLICT` "An account with this email already exists". Every 401 and 403, including those raised by the security filters (missing, malformed, expired, wrongly signed or wrong-algorithm token), is the same problem-detail JSON with a `WWW-Authenticate: Bearer` header; the detail never says *why* a token was rejected.
- Why: the same message and similar timing at login close the easy enumeration path. Telling a disabled user why they can't get in is only safe once they have proven they own the account. For the filter errors I hand the exception to Spring MVC's exception resolver, so the JSON is built by the same `GlobalExceptionHandler` as every other error instead of a second hand-written copy.
- Trade-offs / alternatives: the 409 on sign-up does reveal that an email is registered. I accept that for now: a sign-up form that silently "succeeds" would need email verification to tell the real owner, and that doesn't exist yet. The login rate limit (D14) also slows down probing. Revisit when email verification arrives.

## D14: A small in-memory login rate limiter (2026-12-01, task H-006)
- Context: without a limit, an attacker can guess passwords as fast as BCrypt allows.
- Decision: my own `LoginRateLimiter`, no extra library: at most 5 attempts per minute for each pair of client address and normalized email, in a fixed one-minute window that starts with the first attempt. Every attempt counts, successful or not. Blocked attempts get `429 RATE_LIMITED` with `Retry-After` in seconds, and never reach the database or BCrypt. Time comes from the injected `Clock`. Windows live in a `ConcurrentHashMap` (updated atomically with `compute`), and expired ones are removed at most once a minute. A warning is logged once per blocked window, with the address but not the email. The client address is `HttpServletRequest.getRemoteAddr()`, which behind a reverse proxy is the proxy rather than the visitor. On the deployment it resolves to the visitor: the prod profile asks Tomcat's valve for `CF-Connecting-IP`, which the CDN in front sets itself and refuses to accept from a client (D78). Getting there took the measurement written up in D76.
- Why: about 60 lines that I can test completely with a movable clock, against a dependency (Bucket4j) for one counter. Keying on address and email together means people behind one shared address (a college network) don't lock each other out, and one attacker can't lock a real user out from elsewhere. Memory stays bounded: only pairs seen in the last minute are kept, and creating a new pair costs one BCrypt check, which caps how fast pairs can grow.
- Trade-offs / alternatives: the state is per instance and lost on restart, fine for one instance; several instances would need a shared store such as Redis. An attacker with many addresses can still try one account slowly from each; a per-account limit would cover that, at the cost of letting attackers lock accounts. Behind a reverse proxy `getRemoteAddr()` is the proxy's address. That turned out to be the optimistic case: on the deployed service the proxy answers from a pool, so for a while there was no working counter at all rather than one shared counter (D76). It is fixed - the address now comes from the CDN's own header (D78) - but it is fixed per platform, and a move to one that sends no such header brings the problem back. A per-account limit would not care about the address, and is the alternative to weigh if that happens.

## D15: CSRF protection stays off for the bearer-token API (2026-12-01, task H-006)
- Context: Spring Security enables CSRF protection by default, which makes every POST without a CSRF token fail.
- Decision: CSRF protection is disabled and sessions are stateless (`SessionCreationPolicy.STATELESS`, no form login, HTTP Basic or logout page). The default security headers stay on (`X-Content-Type-Options`, `X-Frame-Options: DENY`, `Cache-Control: no-store`, ...).
- Why: CSRF works because a browser attaches cookies to cross-site requests by itself. This API authenticates with an `Authorization` header that the browser never adds on its own, and no session cookie exists, so a forged cross-site request arrives without credentials and gets a 401. A CSRF token would protect nothing here. `Cache-Control: no-store` keeps responses that contain tokens out of caches.
- Trade-offs / alternatives: this changes as soon as a cookie carries a credential. The refresh-token cookie planned next will be `SameSite=Strict`, and its endpoints will also require a custom header (`X-Requested-With`) that a cross-site form cannot send. I will revisit this decision then.
- Update (2026-12-01, task H-007): a cookie now carries a credential, the refresh token, so I checked this decision again. I still use no CSRF tokens.
  - The bearer API is unchanged: it never reads the cookie, so it still needs no CSRF protection.
  - The cookie is only sent to `/api/v1/auth` (its `Path`), and only two endpoints there read it: `POST /refresh` and `POST /logout`. I protect them in two independent ways (details in D19):
    - The cookie is `SameSite=Strict`, so the browser does not attach it to any request that another site starts.
    - Both endpoints refuse a request without `X-Requested-With: helpdesk` with `403`, before they look at the cookie. A cross-site HTML form can't set custom headers. A cross-site script can only send one after a CORS preflight, and this API allows no other origin (a test checks that the preflight gets no `Access-Control-Allow-Origin`).
  - Even a successful forged refresh would gain the attacker nothing: the new access token is in the response body, which another origin can't read. A forged logout is a nuisance, not a breach, and the header stops it anyway.
  - Spring's CSRF token support would need a second cookie plus a token endpoint, and the frontend would have to echo the token back. That protects the same two endpoints that the header already protects.

## D16: No database transaction around password hashing (2026-12-01, task H-006)
- Context: one BCrypt check at strength 12 takes a few hundred milliseconds. A method-level `@Transactional` takes a pooled database connection at the start and holds it until the end.
- Decision: `login` and `register` are not `@Transactional`. Login runs the rate limit, reads the user in the repository's own short read transaction, checks the password without any transaction, and writes `last_login_at` in its own short transaction (`TransactionOperations`). Sign-up hashes the password first and saves it with one atomic `saveAndFlush`; only a violation of the unique email constraint (`users_email_key`) becomes a 409, other integrity errors stay 500s. Sign-up and login also ignore any `Authorization` header, so a stale token can't block them.
- Why: with the default pool of 10 connections, a burst of logins holding a connection for the whole hash would make every other request wait for a connection. Keeping the hash outside transactions means a connection is held only for the few milliseconds of real database work.
- Trade-offs / alternatives: the read and the login-time write are two transactions instead of one. Nothing depends on them being atomic, because the login time is informational. A larger pool would only hide the problem.

## D17: Rotating refresh tokens in families, stored as SHA-256 hashes (2026-12-01, task H-007)
- Context: access tokens live 15 minutes (D12). Users should stay signed in for days without the app keeping a long-lived credential where JavaScript can read it, and a stolen long-lived token must not work forever.
- Decision:
  - A refresh token is 32 random bytes from `SecureRandom`, sent as 43 base64url characters. The `refresh_tokens` table stores only its SHA-256 hash (lowercase hex, unique, checked by a constraint). The raw value is never stored or logged.
  - Every login or sign-up starts a **family** (`family_id`, a UUID). Each refresh marks the presented token `ROTATED`, creates the next token of the same family with a full lifetime (`JWT_REFRESH_TTL`, 7 days) and links the two through `replaced_by_id`.
  - A token that is presented again after it was rotated means someone kept a copy. The whole family is revoked (`REUSE_DETECTED`), and the server logs a warning. Logout revokes the family (`LOGOUT`). A refresh for a disabled user revokes it (`USER_DISABLED`). Every refresh failure is the same `401` "Session expired, please sign in again".
  - Concurrency is handled with row locks in PostgreSQL:
    - A refresh reads its token with `SELECT ... FOR UPDATE`, so two refreshes of one token run one after the other.
    - Revoking a family first locks the family's usable tokens and then runs a bulk `UPDATE`. If a rotation of that family is in flight, the lock waits for it to commit, and the `UPDATE` (a new statement with a fresh snapshot under READ COMMITTED) then also revokes the token that rotation just created. A test holds such a rotation open on purpose and fails if the lock is removed.
  - `rotate` is `@Transactional(noRollbackFor = UnauthorizedException.class)`, and so is `AuthService.refresh`, which wraps it. The revocations must be committed even though the method then throws a `401`; Spring's default (roll back on any runtime exception) would quietly undo them.
  - A daily job (03:30 UTC, `helpdesk.refresh-token.cleanup-cron`, off in tests) deletes tokens that expired more than a day ago.
- Why:
  - Rotation makes every token single-use, so a copied token is either useless or gives itself away the first time both copies are used.
  - Families let me end exactly one login (one device) without signing the user out everywhere.
  - SHA-256 is enough here, unlike for passwords: the input is 256 random bits, which can't be guessed, so a slow hash would only slow down every refresh. A plain hash also allows a direct lookup through the unique index.
  - With hashes only, a database leak gives the attacker nothing to send.
- Trade-offs / alternatives:
  - A JWT as the refresh token could not be revoked or rotated without a table anyway.
  - The server-side table costs one row per login and refresh, which the cleanup job bounds.
  - If the response to a successful refresh is lost on the network, the client still holds a used token, and the session ends when it retries more than 10 seconds later. That is the price of single-use tokens.
  - Disabling a user does not revoke their families at that moment. The next refresh does, and the access token expires within 15 minutes. The user admin task can revoke them directly.
  - Update (2026-12-02, task H-008): deactivating a user, changing their role or changing their own password now revokes their families at once (D23, D24). The refresh-time check for disabled users stays as a second line of defence.

## D18: A 10-second grace window before a reused token counts as stolen (2026-12-01, task H-007)
- Context: with strict rotation, two browser tabs that refresh at the same moment both send the same cookie. The row lock lets the first one rotate the token, and the second then finds it already used. Without special handling that looks like theft, and the user would be signed out for nothing.
- Decision: a token rotated less than `helpdesk.refresh-token.reuse-grace-period` ago (default 10 s) gets a plain `401` and nothing else: no revocation, no warning, only a debug log line. Later reuse revokes the family. The same rule applies on logout: within the window it is a normal logout from a tab that hasn't seen the new cookie yet, later it counts as reuse. The frontend retries a failed refresh once, because the browser's cookie jar then already holds the new token from the other tab. The setting must be zero or more and shorter than the token lifetime, or the app refuses to start.
- Why: 10 seconds covers parallel requests and slow networks with room to spare, and it is short enough that an attacker can't plan around it. Inside the window the old token still can't be used: it only fails without side effects.
- Trade-offs / alternatives:
  - A thief who replays a token within 10 seconds of the real rotation is not detected. They gain nothing (the replay is refused), but the alarm is missed; the next replay after the window still triggers it.
  - Returning the same new token to both tabs would avoid the 401, but would mean keeping the raw token around for those 10 seconds, which breaks "only hashes are stored".
  - Every refresh failure keeps the same message, so a caller can't tell a race from a dead session. I accept that and use the retry-once rule instead.
  - I don't clear the cookie on a refresh `401`. In the two-tab race, the losing tab's response could arrive after the winner's new cookie and delete it.

## D19: The refresh token travels in a locked-down cookie, and its endpoints need a custom header (2026-12-01, task H-007)
- Context: the browser app needs to keep the refresh token somewhere that survives a page reload but that page scripts can't read, and the cookie endpoints must not be usable by other sites.
- Decision:
  - One helper (`RefreshTokenCookies`) builds every `Set-Cookie`: name `helpdesk_refresh`, `HttpOnly`, `SameSite=Strict`, `Path=/api/v1/auth`, `Max-Age` = the token's remaining lifetime, and `Secure` unless `helpdesk.refresh-token.cookie-secure` is false.
    - Only the `dev` and `test` profiles set it to false, for plain `http://localhost`. There is deliberately no environment variable for it, and a test binds the production settings and checks that `Secure` is on.
    - Clearing uses the same attributes with `Max-Age=0`; otherwise the browser would keep the original cookie.
  - Sign-up and login set the cookie, and their JSON body is unchanged. `POST /auth/refresh` reads only the cookie (no body). `POST /auth/logout` revokes the family, clears the cookie and always answers `204`, even with no cookie or an unknown one.
  - Both endpoints require `X-Requested-With: helpdesk` (else `403 FORBIDDEN`). They are public in the security chain, and the bearer-token resolver ignores the `Authorization` header there, so an expired access token can't block a refresh or a logout.
- Why:
  - `HttpOnly` keeps the token away from XSS. `SameSite=Strict` together with the header covers CSRF (see the D15 update).
  - `Path` limits where the browser sends it, so ordinary API calls never carry it.
  - `Max-Age` makes the browser drop the cookie when the server would refuse it anyway.
  - Idempotent logout means the client never has to handle an error just to sign out.
- Trade-offs / alternatives:
  - `localStorage` would be simpler for the frontend but readable by any injected script.
  - `SameSite=Strict` means that a user who follows a link to the app from another site starts without a refresh cookie on that first navigation. That doesn't affect the app's own API calls, which are same-site.
  - If the frontend is ever served from another site than the API, the cookie and CORS setup have to be revisited.

## D20: My own page format and an allow-list for sorting (2026-12-02, task H-008)
- Context: the user list is the first list endpoint, and tickets will follow. Spring can bind `page`, `size` and `sort` into a `Pageable` and serialize a `Page` by itself.
- Decision:
  - Every list returns my own record `PageResponse` (`content`, `page`, `size`, `totalElements`, `totalPages`), built from a Spring `Page`.
  - `PageRequests` parses the three parameters itself: `page` 0 or more, `size` 1 or more and capped at 100, and `sort` as `field` or `field,asc|desc`, where the field must be on the endpoint's allow-list. Every invalid value becomes `400 VALIDATION_FAILED` with all field errors at once.
  - Every sort gets the id as a final tie-breaker in the same direction.
- Why:
  - Spring's `Page` JSON contains internal details and has changed shape between versions; my own record makes the response a fixed part of the API.
  - With a bound `Pageable`, `sort=anything` reaches Hibernate, and an unknown property only fails inside the query, as a 500. The allow-list turns that into a clear 400 before any SQL runs, and a client can't sort by a column it should not see, such as the password hash.
  - Without the id tie-breaker, rows with the same `createdAt` can come back in a different order on each query, so a row can show up on two pages or on none.
  - A page number whose row offset (page x size) doesn't fit an `int` is a 400 too: Spring Data passes the offset to the query as an `int` and would otherwise fail with a 500.
- Trade-offs / alternatives: only one sort field per request; enough for now. A size above 100 is capped rather than refused, and the response's `size` shows the size actually used. Validating the bound `Pageable` afterwards would also work but leaves Spring's quirks in place (for example a `sort` value with several commas).

## D21: The last active admin is protected with row locks (2026-12-02, task H-008)
- Context: if no active admin is left, nobody can manage users any more; the only way back is editing the database by hand. A plain check ("are there at least two active admins?") is not enough when two admins act at the same moment: under PostgreSQL's default isolation (READ COMMITTED) two admins demoting each other both count two admins, each updates a different row, both commit, and none is left. This is called write skew: the rule spans several rows, so no single row conflict stops it.
- Decision:
  - Before any change that touches a user's role or active flag, `UserService.update` locks every active admin row with `SELECT ... FOR UPDATE` (Hibernate uses `FOR NO KEY UPDATE` on PostgreSQL), always ordered by id, and then locks the target user's row.
  - The change is refused with `409 CONFLICT` when it would remove an active admin and no *other* active admin is among the locked rows.
  - Name-only changes don't take the admin locks.
- Why:
  - The second transaction waits for the first one's locks. When it gets them, PostgreSQL checks the locked rows again against the `WHERE` clause, so the admin who was just demoted is no longer returned, and the count is correct.
  - Locking in id order means two transactions always ask for the same rows in the same order, so they can't wait for each other in a circle (a deadlock).
  - I proved it with a test that holds the first demotion open until the second one waits for the lock, and with five plain parallel runs. With the lock removed, all six runs fail and no admin is left.
- Trade-offs / alternatives:
  - `SERIALIZABLE` isolation would also catch the write skew, but the losing transaction fails with a serialization error that needs a retry loop, and it changes the behaviour of the whole transaction.
  - A database trigger that counts admins would protect even manual SQL, but it puts business rules in the database where they are harder to test and explain.
  - An advisory lock is lighter but invisible in the schema and easy to forget in a new code path.
  - Admin changes are rare, so making them wait for each other costs nothing in practice.
  - A user promoted to admin by a transaction that commits while my lock statement runs is not counted. That can only cause a refusal that wasn't needed, never zero admins.

## D22: Admins can't demote or deactivate themselves (2026-12-02, task H-008)
- Context: an admin who removes their own admin role or disables their own account locks themselves out at once, and if they were the only admin, the whole system too.
- Decision:
  - `PATCH /users/{id}` on your own id with a different role or with `active: false` gets `409 CONFLICT` ("Ask another admin to do it"). Changing your own name, or sending your current role and `active: true` again, is allowed.
  - User admin needs the role `ADMIN` twice: a URL rule in the security filter chain, and `@PreAuthorize("hasRole('ADMIN')")` on the controller.
- Why:
  - Demotion is easy to click by mistake and hard to undo alone, so it should need a second person.
  - The URL rule runs before the request body is read, so an agent or customer always gets a `403` and never learns about validation rules from a `400`. The annotation keeps the controller safe if the URL rule is ever changed; a test calls the controller bean directly to prove it works on its own.
- Trade-offs / alternatives: an organization with a single admin must first make a second admin to hand over the role. With this rule, the last-admin check (D21) can only fire in a race, or when the acting admin was demoted moments ago and still holds an access token saying ADMIN; a test covers that case. The order of the checks in `PATCH` is: unknown user (404), yourself (409), last admin (409), caller still an active admin (403). The last-admin check comes before the caller check so that in the race the loser gets the meaningful "last active admin" answer; both refuse the change either way.

## D23: Deactivation and role changes end every session at once (2026-12-02, task H-008)
- Context: a disabled user must not keep working, and a demoted admin must not keep admin rights. Access tokens carry the role and can't be revoked (D12); refresh tokens can (D17).
- Decision:
  - Deactivating a user revokes all their usable refresh tokens with reason `USER_DISABLED`. Changing their role revokes them with the new reason `ROLE_CHANGED` (migration V4 adds it, and `PASSWORD_CHANGED`, to the check constraint).
  - The revocation runs in the same transaction as the change, so both commit together or not at all. Like a family revocation, it first locks the user's usable tokens and then runs one bulk update, so a refresh that is running at that moment can't slip a new token through.
  - Reactivating a user revokes nothing; they sign in again with their password.
- Why:
  - The next refresh of any of the user's devices gets a `401`, so the change takes effect within the 15-minute lifetime of the access token they already hold, at most.
  - After a role change the user signs in again, and the new token carries the new role. A promotion, too, only takes effect after a fresh password login.
- Trade-offs / alternatives:
  - An access token issued before the change keeps working for up to 15 minutes. I accept that, like D12: checking the database on every request would remove the main benefit of stateless JWTs, and the window is short.
  - The user admin endpoints are the exception: every request there checks in the database that the caller is still an active admin (`403` otherwise). Without that, an admin deactivated a minute ago could reactivate themselves or create a new admin account with their old token, and the deactivation would be undone for good. It costs one primary-key lookup on rare admin requests; for role and active changes it reuses the locked admin rows from D21. `/auth/me` already reads the user from the database.
  - A token blacklist or a per-user "tokens valid after" timestamp checked on every request would close the window, at the cost of a database or cache lookup per request. Worth it later if a customer needs instant lockout.

## D24: Changing your own password keeps this session and ends the others (2026-12-02, task H-008)
- Context: users need to change their password, often because they think someone else knows it. Then any session the other person has must end, but the user should not be thrown out of the page they are using.
- Decision:
  - `POST /api/v1/auth/change-password` needs an access token and `{currentPassword, newPassword}`.
  - It checks, in order:
    - the new password follows the password rules and differs from the current one (`400`, field `newPassword`);
    - the account is still active (`401`);
    - the login rate limit (`429`);
    - the current password (`401` "Current password is incorrect").
  - On success it stores the new hash and revokes every usable refresh token of the user with reason `PASSWORD_CHANGED`, except the family of the refresh-token cookie sent with the request, if that token is usable and belongs to this user. Without such a cookie every session ends.
  - The BCrypt check and the new hash are computed outside any transaction (D16). The short write transaction locks the user's row and only writes if the stored hash is still the one the current password was checked against.
- Why:
  - The cookie travels to `/api/v1/auth/*` anyway, so it identifies the current session without any new client code.
  - Sharing the login rate limiter (same key: client address and email) stops someone with a stolen access token from using this endpoint to guess the password, and they can't double their attempts by switching endpoints.
  - The hash comparison in the write transaction means two parallel changes can't both win with the same old password.
  - No `X-Requested-With` header is needed here: the request is authenticated by the bearer token, which a cross-site page can't send, and the cookie only decides which session survives.
- Trade-offs / alternatives:
  - The wrong-current-password answer is a `401`, like a failed login. A client that refreshes and retries on every `401` must treat this endpoint differently; the API docs say so. A `400` or `403` would avoid that, but would not match how a wrong password is answered elsewhere.
  - Access tokens of the ended sessions work until they expire (at most 15 minutes), as in D23.
  - No email is sent about the change. Notifications (D57) are only about tickets so far.

## D25: Values of the wrong type are field errors (2026-12-02, task H-009)
- Context: a JSON body with `"role": "BOSS"` or `"active": "yes"` used to get the general "Request body is missing or is not valid JSON." answer, and a path value like `/sla-policies/CRITICAL` got Spring's own message, which repeats the value that was sent. A client can't tell which field is wrong from either.
- Decision:
  - When Jackson rejects one value (a `MismatchedInputException` with a path), `GlobalExceptionHandler` answers `400 VALIDATION_FAILED` with one entry in `errors`: the field path in the same style as bean validation (`nested.count`, `items[1]`) and a message built from the type Java expected ("Must be one of: …", "Must be a whole number.", "Must be true or false.", "Must be text.").
  - Path and query parameters that can't be converted get the same shape, with the parameter name as `field`.
  - A body that is not JSON at all, or not an object, keeps the general message.
  - A number too large for its field (Jackson's `InputCoercionException`) is "Is out of range." on that field, in the body and in the URL.
  - Jackson's `ACCEPT_FLOAT_AS_INT` is switched off (`spring.jackson.deserialization.accept-float-as-int: false`), so `90.9` for a whole-number field is a field error instead of being cut to `90`.
- Why: clients and the future frontend can show the error next to the right input, and the answer looks the same as every other validation error. Building the message from the expected type, never from the rejected value, means nothing the client sent is echoed back.
- Trade-offs / alternatives: only the first wrong value is reported, because Jackson stops at the first one; bean validation errors come in a second round after that is fixed. Parsing every field as text and validating it myself would report all at once, but would throw away typed request records.

## D26: Ticket priority lives in the `sla` package (2026-12-02, task H-009)
- Context: `Priority` (LOW, MEDIUM, HIGH, URGENT) is needed by SLA policies now and by tickets from H-010 on.
- Decision: `io.github.viveksadhu9725.helpdesk.sla.Priority`, with `oneLevelUp()` for escalation (URGENT stays URGENT). The constant order is the order from least to most urgent.
- Why: the SLA package defines what each priority means (its deadlines). Tickets will depend on `sla` anyway (to compute due times), so the dependency goes one way: `ticket` → `sla`. Putting it in `ticket` would make `sla` depend on `ticket` and the two packages depend on each other.
- Trade-offs / alternatives: a `common` package would also avoid the cycle, but `common` is for technical helpers, not domain types.

## D27: Categories: unique names ignoring case, admin-only inactive list, delete with a seam (2026-12-02, task H-009)
- Context: admins manage ticket categories; everyone signed in reads them.
- Decision:
  - Names are unique through a unique index on `lower(name)`, plus a check that names are trimmed and not empty. The service checks first for a clear `409`, and also turns a violation of that index (two parallel requests) into `409`.
  - `GET /categories?all=true` from anyone but an admin is a `403`, through `@PreAuthorize("!#all or hasRole('ADMIN')")`. The role in the token is enough here: inactive categories are not secret, so this read does not check the database again.
  - The list is sorted in Java (case-insensitive), not in SQL.
  - `GET /categories/{id}` exists, for anyone signed in and also for inactive categories, so the `Location` header of a create points to something readable.
  - `DELETE` deletes the row for now. `CategoryService.delete` documents the spot where, once tickets refer to categories, a category in use is deactivated instead.
- Why: a 403 tells a client clearly that it asked for something it can't have; silently returning only active categories would hide a bug in the client. PostgreSQL orders text by the database's collation, which differs between installations (spaces and `/` are treated differently), so sorting a short list in Java gives the same order everywhere.
- Trade-offs / alternatives: a `citext` column would also give case-insensitive uniqueness, but needs an extension and changes how every comparison works. `DELETE` answers `204` both when it deletes and (later) when it deactivates; the client can read the category afterwards to see which happened.

## D28: SLA policies keyed by priority and checked in three places (2026-12-02, task H-009)
- Context: each priority has a first-response and a resolution target in minutes. There are always exactly four.
- Decision:
  - `sla_policies` uses the priority as its primary key: there is no separate `id`, and the four rows are seeded by migration V6 and only updated (`PUT /sla-policies/{priority}`), never created or deleted. The table has `updated_at` only.
  - Rules: both values are whole numbers from 1 to 86400 (60 days), and the first response is due before the resolution. The request record checks the range, the service checks the order (`400` on `firstResponseMinutes`), and the database checks all of it again.
  - `SlaPolicy.dueTimes(from)` is a pure function (from + minutes, wall-clock); `SlaPolicyService.dueTimes(priority, from)` loads the current policy and calls it. Tickets that already have due times keep them when a policy changes.
- Why: with a natural key there is nothing to keep in sync between an id and the priority, and an unknown priority in the URL is simply a `400`. The 60-day cap catches typos such as hours entered as minutes. Recomputing the deadlines of open tickets after a policy change would move deadlines customers were already promised.
- Trade-offs / alternatives: the task list described an `id` and `created_at` as well; I left them out because the rows are never created through the application. Business hours and holidays are out of scope.

## D29: Settings: a whitelist in code, defaults in code, a row only when changed (2026-12-02, task H-009)
- Context: admins need to change a few values without a deploy (`ai.auto_apply_classification`, `ticket.auto_close_days`, `ticket.reopen_window_days`), and other code needs to read them with the right type.
- Decision:
  - The enum `SettingKey` holds each key with its type (`BOOLEAN` or `INTEGER`), default, range and description. It is the whitelist: any other key is `404`. The database accepts the same keys only (check constraint), so a new setting needs a constant and a migration.
  - `app_settings` starts empty. A row means an admin changed the setting; the API shows that as `overridden`. Writes are one `INSERT ... ON CONFLICT (key) DO UPDATE`, which also records `updated_at` (from the application clock) and `updated_by`.
  - Values are validated by type and range and stored in a canonical form (`"TRUE"` → `true`, `"05"` → `5`). The API returns typed JSON values. `PUT` accepts JSON booleans, numbers and text.
  - Other code reads `settingsService.getBoolean(...)` / `getInt(...)`. Asking for the wrong type is an `IllegalArgumentException` (a bug). A stored value that is no longer valid (only possible by editing the database, or after narrowing a range) falls back to the default with a warning in the log.
  - All settings endpoints, reads included, are admin-only and check that the caller is still an active admin.
- Why: defaults in one place (the code) can't drift from seed rows, and "reset to default" later is just deleting the row. The upsert means two admins changing a setting for the first time at the same moment can't fail on a duplicate key. The fallback keeps one bad row from breaking every ticket operation that reads the setting; the warning makes it visible.
- Trade-offs / alternatives: one table per setting type, or a JSON column, would let the database check types, but three settings don't justify it. Caching settings in memory would save a query per read; not needed at this size.

## D30: One shared "still an active admin" check (2026-12-02, task H-009)
- Context: D23 made user administration check in the database that the caller is still an active admin, because an access token stays valid for up to 15 minutes after a demotion. Categories, SLA policies and settings are admin changes too.
- Decision: the check moved from `UserService` into the component `AdminAccess` (`user` package). Every admin write (and every settings read) calls `requireActiveAdmin(actorId)` first; a refusal is `403` "Your admin access has ended. Please sign in again." and a warning in the log. The role is still checked twice before that, as for users (D22): by a URL rule before the body is read, and by `@PreAuthorize`.
- Why: one implementation means one message, one log line and one test for the rule, and a new admin feature only has to call it.
- Trade-offs / alternatives: the same check could run in a filter for every admin URL, but then the URL list and the services would have to stay in sync; calling it in the service keeps it next to the code it protects.

## D31: The database builds the ticket number from the id (2026-12-07, task H-010)
- Context: people need a readable number ("HD-1042") to talk about a ticket. It must be unique and never missing.
- Decision: `number` is a stored generated column, `GENERATED ALWAYS AS ('HD-' || id::text) STORED`, with a unique constraint, and the identity starts at 1001. I checked on PostgreSQL 17.12 that it works with an identity column, comes back with the `INSERT ... RETURNING`, and that a hand-written number is refused in an insert and in an update. Hibernate reads it with `@Generated`. That annotation only covers inserts, so the column is also `updatable = false`; otherwise every later change of a ticket would send the number and fail.
- Why: my first idea was to set the number in a second statement after the insert. That needs a nullable column and an extra update, and every other way to insert a ticket could forget it. A generated column is right by definition and costs no second statement. Starting at 1001 makes the first numbers look real.
- Trade-offs / alternatives:
  - A default from a separate sequence would let number and id differ, but then a number could be written by hand, and there would be two counters to explain.
  - Numbers can have gaps: a rolled-back insert uses up an id. Gap-free numbers would make all inserts wait for each other.
  - Numbers show roughly how many tickets exist. That is fine for one organization, and access never depends on an id being secret (D33).

## D32: What customers and staff may set on a new ticket (2026-12-07, task H-010)
- Context: customers and staff (agents and admins) create tickets through the same endpoint. Agents also enter tickets for people who call or walk in.
- Decision:
  - A customer's ticket is always their own and `MEDIUM`. If a customer sends `priority` or `customerId`, even their own id, the answer is `400` on that field.
  - Staff must send `customerId`, and it must be an active user with the role `CUSTOMER`. They may send a priority.
  - Both deadlines are set at creation from the SLA policy of the priority, counted from exactly the stored `createdAt`. That is why `Ticket` sets its own creation time instead of using `AuditedEntity`, which only knows it during the insert.
  - Lengths are counted in code points (`@CodePointLength`). Null characters and half emoji (a lone surrogate) are refused, because the database can't store them.
  - Enum values in JSON are names only. Jackson would also read a number as a position in the enum, so `"priority": 1` would quietly mean MEDIUM; `fail-on-numbers-for-enums` turns that into a field error everywhere. Unknown JSON fields are still ignored, as on every other endpoint.
- Why:
  - Ignoring the extra fields would be simpler for clients, but then a customer could believe that "URGENT" was accepted. An error is honest and shows client bugs early.
  - If customers could choose the priority, everything would be urgent. They will be able to ask for an escalation instead.
  - A ticket always belongs to a customer, so "my tickets" and notifications never need a special case.
  - `String.length()` counts an emoji as two characters and PostgreSQL as one. With `@Size`, a title of three emoji would pass my check, fail in the database and become a `500`.
- Trade-offs / alternatives: two endpoints (one per role) would give each a smaller body, but double the documentation and code for one difference. Unknown, disabled and non-customer ids share one message, which is enough for an agent to fix the id.

## D33: Someone else's ticket is a 404, and ticket access uses the role in the database (2026-12-07, task H-010)
- Context: ticket ids are easy to guess, and tickets contain private text. Access tokens keep their role for up to 15 minutes after a change (D23).
- Decision:
  - For a customer, another customer's ticket gives the same `404` "Ticket not found" as one that doesn't exist. The query itself asks for "this id and this customer", so there is no loaded ticket that a forgotten check could leak.
  - Every ticket request loads the caller (`UserAccess.requireActiveUser`) and uses the role stored in the database. A disabled user gets `401`; a demoted agent has a customer's view at once.
- Why:
  - A `403` would confirm that the ticket exists, so anyone could count and probe tickets.
  - D23 accepts the 15-minute window in general, and closes it where the damage would be large. Reading every customer's tickets after being dismissed is such a case. It also stops a customer who was just promoted from creating a ticket that belongs to an agent.
- Trade-offs / alternatives: one primary-key lookup per ticket request. Creating a ticket needs the user row anyway.

## D34: Ticket lists load everything in one query, and sort by meaning (2026-12-07, task H-010)
- Context: each ticket in a list shows its category, customer and assignee. Loaded one by one, a page of 100 tickets could need 300 extra queries (the N+1 problem). Priority, status and number are text columns, whose alphabetical order is useless: HIGH, LOW, MEDIUM, URGENT, and HD-10000 before HD-9999.
- Decision:
  - The three relations are lazy, and every repository read for the API has an `@EntityGraph` that joins them. A test counts SQL statements with Hibernate's statistics: a page of 2 and a page of 10 both take exactly 3 (caller, page, count), for staff and for customers.
  - `TicketSorting` maps the API's sort names to what is really sorted: `priority` and `status` to a rank computed with `@Formula` (a SQL `CASE`), `number` to the id. Tests compare both ranks with the order of the Java enums.
- Why: all three relations are "to one", so the join never multiplies rows and paging stays in the database. Counting statements is the simplest proof, needs no extra library, and fails as soon as someone removes the graph.
- Trade-offs / alternatives: eager relations would also load in every place that doesn't need them. `@BatchSize` would reduce the extra queries, not remove them. Storing enums as numbers would sort by itself, but makes the table unreadable and ties the data to the order of the Java constants. The computed ranks can't use an index; if sorting by priority gets slow, a stored generated column can replace the formula.

## D35: Deleting a category in use deactivates it (2026-12-07, task H-010)
- Context: D27 left a place for this rule. Tickets now refer to categories, and the foreign keys (`ON DELETE RESTRICT`) refuse to delete one in use.
- Decision:
  - `DELETE` deactivates a category that any ticket has as its category or as a suggestion, open or closed. Otherwise it deletes the row. Both answer `204`, and the log says which happened.
  - `CategoryService` asks the interface `CategoryUsage`, which the `ticket` package implements.
  - Creating a ticket takes a shared lock on the category row (`FOR SHARE`); deleting takes an exclusive one before it looks for tickets. Editing a category takes the exclusive lock too, so an edit that started earlier can't write an old `active = true` over the delete.
- Why:
  - Old tickets keep their category, also for reports.
  - With the interface, `ticket` depends on `category` but not the other way round, the same idea as in D26.
  - Without the locks, a delete and a new ticket at the same moment both pass their checks, and one of them fails on the foreign key as a `500`. With them, the second one waits and then gives the right answer. Tests hold one transaction open while the other one waits to prove it. Shared locks don't block each other, so tickets in the same category don't wait for each other.
- Trade-offs / alternatives: trying the delete and catching the foreign-key error is shorter, but the failed statement aborts the PostgreSQL transaction, so the deactivation would need a new one.

## D36: Text search uses trigrams (pg_trgm), not full-text search (2026-12-07, task H-011)
- Context: agents search by what they remember: part of a word, a room number, an error code, a ticket number. Tickets are short texts with typed-in names and codes, and not all of them are in one language.
- Decision:
  - `q` is split at spaces. Every word must be somewhere in the title or the description (`ILIKE '%word%'`). A word that is a number, with or without `HD-`, also matches the start of the ticket number.
  - Migration V9 adds the PostgreSQL extension `pg_trgm`, one GIN index on the trigrams of title and description, and a `varchar_pattern_ops` index for the start of the number.
  - `%`, `_` and `\` are escaped. `q` is limited to 100 characters and 10 words, and a null character is a `400` because the database can't take it.
- Why:
  - Full-text search compares whole words after cutting them to a stem. It can match the beginning of a word (`rece:*`) but not the middle, it needs one language for the stems, and it splits codes like `err_0x8` in its own way. The PostgreSQL 17 documentation says a trigram index supports `LIKE` and `ILIKE` with the text anywhere, and that is what people expect from a search box.
  - Every word separately, because "hostel wi-fi" should find "Wi-Fi is down ... in the hostel".
  - `HD` alone is not treated as a number. It starts every number, so "HD projector" would find everything about projectors.
  - `ILIKE` comes from Hibernate, not from JPA. JPA's `lower(title) like` would need a second kind of index on `lower(title)`.
- Measured on PostgreSQL 17 with generated tickets: for one rare text in 50,000 tickets, 300 ms without the index and 1.5 ms with it. With 500 tickets PostgreSQL doesn't choose the index, because reading the whole small table is just as fast. So the test with 500 tickets switches the other ways off and checks that the index can answer the query Hibernate really sends.
- Trade-offs / alternatives:
  - No word forms (`printing` doesn't find "printer"), no ranking by relevance, and `wifi` doesn't find "Wi-Fi". Full-text search would give the first two. The planned similar-ticket search with embeddings finds tickets by meaning.
  - Words of one or two letters have no trigram to look up, so PostgreSQL reads the tickets one by one. I still allow them: "PC" and "TV" are real searches. The limit of 10 words is for this case: 50 one-letter words took several seconds on 50,000 tickets.
  - The trigram index is large and makes writing a ticket a little slower. PostgreSQL's pending list (`fastupdate`, on by default) softens that.

## D37: Filter rules: staff filters are refused for customers, ids are not checked (2026-12-07, task H-011)
- Context: one list endpoint serves customers and staff, with ten filters.
- Decision:
  - `assigneeId`, `unassigned`, `customerId` and `breached` are for staff. A customer who sends one gets a `400` on that field, even for their own id. A customer's query always starts with "belongs to me", whatever else is sent.
  - Unknown ids, and an `assigneeId` that is not an agent, give an empty page, not an error.
  - `unassigned` and `breached` have three states: `true`, `false` (the opposite) and left out.
  - `createdFrom` and `createdTo` are moments with a time zone, not dates. The start is included, the end is not.
  - Only `status` and `priority` can be repeated. Any other parameter sent twice is a `400`; Spring would use the first of two ids and join two search texts with a comma.
  - A badly encoded query string (`q=100%` with a bare percent sign) is a `400`. Tomcat throws its own exception for it, which ended as a `500` before. Only a test against a real Tomcat shows that; MockMvc has no such parser.
  - Filters that contradict each other (`createdFrom` after `createdTo`, `assigneeId` with `unassigned=true`) are a `400`.
- Why:
  - The `400` is the same rule as in D32: an ignored filter would show a list that isn't what was asked for.
  - A demoted agent can still have tickets. If `assigneeId` had to be an agent today, nobody could find those tickets to hand them over. The same goes for disabled customers and inactive categories.
  - "1 December" starts 5.5 hours earlier in India than in UTC. The client knows the user's time zone, the server doesn't. With an open end, December is "from 1 December to 1 January", and two neighbouring periods never count a ticket twice.
  - Spring reads a bare number as milliseconds since 1970, so `createdFrom=2026` would quietly mean 1970. `IsoInstantConverter` replaces that for every query parameter.
- Trade-offs / alternatives: plain dates would be shorter to type, but the server would have to guess a time zone. A typing mistake in an id looks like "no tickets"; the web app will offer lists to choose from.

## D38: Only indexes that a list query uses (2026-12-07, task H-011)
- Context: every index makes each insert and update slower. My first plan listed one for almost every filter.
- Decision:
  - `(status, created_at DESC, id DESC)` and `(assignee_id, created_at DESC, id DESC)` replace the indexes on status and assignee alone. They return the tickets already in list order, so a page reads 20 entries and sorts nothing.
  - A partial index on `(created_at DESC, id DESC)` with only the tickets that missed a deadline.
  - Not added: an index on priority, one on due dates, and one for unassigned tickets only.
- Why not those:
  - Priority has four values, so an index on it alone skips little. A queue also filters by status, and the status index leaves few tickets to check.
  - "Due next" lists look at open tickets. The status index finds those, and sorting a few hundred is fast. The job that looks for missed deadlines can bring its own index when its query exists.
  - The index on assignees is for all tickets, not only open ones, because an agent's history uses the same filter. It also counts the unassigned ones.
- Proof: a test with 500 tickets runs `EXPLAIN` on the SQL that Hibernate sent and looks for the names of the indexes. Reading the whole table is switched off for that check, because for 500 short tickets it costs about the same as an index, and the free choice changed from run to run. In a separate database PostgreSQL chose the status index by itself with 2,000 and with 50,000 tickets. It also checks that a page of 100 takes the same 3 statements as a page of 5.
- Trade-offs / alternatives: with several statuses at once, PostgreSQL can't read the status index in list order; it sorts the matches or walks through the newest tickets instead. Both are fast for one page.

## D39: The ticket workflow is a table, not if-statements (2026-12-07, task H-012)

- Context: tickets have five statuses and only eight allowed moves, each with its own rules about who may do it and what else changes.
- Decision: `TicketStateMachine` holds one list. Each entry says from, to, who (`OWNER`, `AGENT`, `ADMIN`, `SYSTEM`) and which side effects. Everything not in the list is a `409 INVALID_STATUS_TRANSITION`, and the message lists the moves this caller does have.
- Why:
  - I can read the whole workflow in one place, and the error message comes from the same data, so it can't be out of date.
  - The test has its own table, written by hand, and goes through every pair of statuses for every kind of caller (125 combinations). A new status fails the test until I decide about each of its moves.
  - `SYSTEM` is in the list for two moves that come later: back to `IN_PROGRESS` when the customer comments, and closing after `ticket.auto_close_days`.
- Trade-offs / alternatives:
  - Spring Statemachine is a whole framework for eight rows.
  - The reopen window is not in the table, because it needs the time and a setting. The service checks it for the `REOPEN` effect. A customer can reopen up to and including `resolvedAt` plus the window; agents and admins at any time, because they reopen for a reason and not out of habit.
  - Any agent can move any ticket, also a colleague's. A small team covers for each other, and the assignee stays the same.

## D40: A note with a status change is refused until comments exist (2026-12-07, task H-012)

- Context: `POST /tickets/{id}/status` should accept a `note` that becomes a comment, but there is no comments table yet.
- Decision: the field is part of the request, and any value gets a `400` on `note`.
- Why: unknown JSON fields are ignored in this API, so without the field a note would disappear and the agent would think the customer got it. When comments arrive, the check is replaced by saving the comment. No data has to be moved.
- Trade-offs / alternatives: a temporary `note` column or table would need a migration now and another one to move the notes later.
- Superseded (2026-12-07, task H-013): comments exist now, so a note is saved as one (D47).

## D41: Who may assign a ticket (2026-12-07, task H-012)

- Decision:
  - Agents take free tickets and give back their own. Assigning or unassigning anyone else is a `403`.
  - An agent can't take a ticket that a colleague already has (`409`). An admin can hand it over.
  - Admins assign any active agent or admin, and unassign anyone.
  - The current assignee again is a `200` without a change, even if that person has been disabled since.
  - A closed ticket can't be assigned (`409`), because there is nothing left to do on it and the reports should show who really worked on it.
  - `assigneeId` must be in the JSON. `null` means unassign; leaving it out is a `400`.
  - For the whole API: text is no longer read as a number or a boolean (`JsonConfig`). Jackson turned `"assigneeId": ""`, which an empty form field sends, into `null`, and the ticket lost its assignee. Clients that send numbers as text (`"3"`) now get a `400`.
- Why: if agents could take tickets from each other, the second of two agents who click "take" would win and the first one would not notice.
- Trade-offs / alternatives: when an agent is ill, an admin has to reassign their tickets. Colleagues can still move them through the workflow. Giving back a ticket in progress leaves it `IN_PROGRESS` without an assignee; the filter `unassigned=true` finds it.

## D42: A new priority means new due times, and when a breach mark goes away (2026-12-07, task H-012)

- Decision:
  - Changing the priority or escalating counts both due times again from `createdAt`, with the SLA policy as it is now.
  - Each breach mark is looked at separately. It is removed only if its own new due time is later than now. Exactly now or earlier keeps it.
  - These requests never set a mark. The job that looks for missed deadlines does that (D52). Since H-015 `RESOLVED` tickets keep their due times and marks (D53).
  - Escalation works once per ticket, only for its customer, and not for `RESOLVED` or `CLOSED` tickets. An `URGENT` ticket can be escalated too: priority and due times stay, but the team sees the reason. Counting again could even move the deadline back if the policy was relaxed in the meantime.
- Why: counting from `createdAt` means nobody gains time by changing the priority back and forth. A mark for a deadline that is now in the future would be wrong, and a mark for one that has passed is still true.
- Trade-offs / alternatives: after an escalation a due time can already be in the past. That is honest: an urgent ticket from yesterday is late. A first response that came after the old deadline but before the new one keeps its mark if the new deadline has passed as well.

## D43: Optimistic locking instead of row locks for ticket changes (2026-12-07, task H-012)

- Context: two people can change the same ticket at the same moment, or one of them works with an old page.
- Decision:
  - `Ticket` has a JPA `@Version`. Every update says "only if the version is still the one I read". The second of two simultaneous requests updates nothing, and `GlobalExceptionHandler` turns that into `409 CONFLICT`.
  - `PATCH` requires the client's `version` in the body. `assign` accepts one. Status changes and escalation need none: the workflow and "once per ticket" already refuse a request that comes too late.
- Why:
  - All ticket changes touch one row, so the version is enough. With a row lock the second of two admins would wait and then overwrite the first one's choice without knowing. Counting admins (D21) is different: that rule is about several rows, so it needs locks.
  - In the body rather than in an `If-Match` header: it is part of the ticket JSON anyway, it shows up in Swagger like any other field, and a missing one is a normal validation error.
- Proof: `TicketConcurrencyTest` holds one request open in a real PostgreSQL while a second one changes the same ticket. Without `@Version` all its tests fail.
- Trade-offs / alternatives: now and then somebody gets a `409` although the two changes had nothing to do with each other, and has to try again.
- Update (2026-12-07, task H-013): comments are the exception. They lock the ticket and wait (D46).

## D44: What counts as the first response (2026-12-07, task H-012)

- Decision: the first status change by an agent or admin sets `firstRespondedAt`. Later ones don't move it. The rule is one method, `Ticket.recordResponse`, and public comments will call the same method. Assigning a ticket or changing its priority doesn't count.
- Why: the customer sees a status change, so they know that somebody is on it. The assignee or the priority is for the team.
- Trade-offs / alternatives: an agent can stop the first-response clock with one click and without a word to the customer. Counting only comments would be stricter; then I only have to remove one call.
- Update (2026-12-07, task H-013): public comments by agents and admins count now too, through the same method. Internal comments don't. A status change counts with or without a note, also with an internal one, because the customer sees the new status.

## D45: A comment remembers the role of its author (2026-12-07, task H-013)

- Context: an internal note must never come from a customer. The role is in `users`, and a PostgreSQL check constraint can only look at its own row.
- Decision: `ticket_comments.author_role` stores the author's role at the moment of writing. With it the database checks `NOT internal OR author_role <> 'CUSTOMER'`. The API shows this role, not the current one.
- Why:
  - The rule holds whatever the application does.
  - It is also the better answer for readers. When an agent becomes a customer, or the other way round, the old conversation must still show which side said what.
- Trade-offs / alternatives: a trigger could look into `users`, but it is hidden logic, and it would judge by the role of today. The database can't notice if the application stores a wrong role; the entity takes it from the author, so there is no second place to get it wrong.
- What customers see of the team: full name and role, no email address. A name makes the answer personal, and the conversation stays on the ticket.

## D46: Comments wait for each other instead of failing (2026-12-07, task H-013)

- Context: a comment also changes its ticket (`updatedAt`, sometimes the first response or the status). With the optimistic locking of D43, two people who write at the same moment would get one comment and one `409`.
- Decision:
  - Adding a comment locks the ticket row (`SELECT ... FOR UPDATE`). A second comment, or a status change that is already being saved, makes it wait. Then it sees the ticket as the other one left it.
  - All other ticket changes stay optimistic, as in D43.
  - `updatedAt` alone doesn't raise the `version` (`@OptimisticLock(excluded = true)`). So a plain comment never makes an edit fail that somebody started before it.
- What that means when two requests meet:

| First | Second | Result |
|---|---|---|
| comment | comment | both are saved; the earlier one is the first response |
| plain comment | status change | both are saved |
| comment that wakes the ticket or is the first response | status change | comment saved, status change gets `409 CONFLICT` |
| status change | comment | both are saved; the comment follows the rules of the new status |
| closing | comment | closed, and the comment gets the "closed" `409` |

- Why: two status changes contradict each other, so one person has to look again. Two comments don't, and nobody should lose a text they just typed. The third row is on purpose: an agent who resolves a ticket while the customer's answer arrives has not read that answer.
- Proof: `TicketConcurrencyTest` plays these meetings against a real PostgreSQL. Without the lock five of its tests fail, without the excluded `updatedAt` two.
- Trade-offs / alternatives:
  - Retrying after a version conflict also works, but it needs a loop around the transaction and can still give up.
  - A comment waits while another change of the same ticket is being saved. Those transactions are short and call no other service.
  - The query locks only the ticket. PostgreSQL can't lock the empty side of an outer join, so it can't load the category and assignee together with the lock.

## D47: Notes, closed tickets and what a comment changes (2026-12-07, task H-013)

- Decision:
  - A `note` on a status change becomes a comment in the same transaction. It is public unless an agent or admin sends `internal: true`. Customers can add public notes to their own moves. This replaces D40.
  - A customer who sends `internal: true` gets a `400` on that field, like for every other field their role may not set (D32). Ignoring it would publish something they wanted to hide.
  - A closed ticket gets no more comments, from nobody, and no internal ones either. The last word goes into the note of the closing move.
  - An internal comment updates `updatedAt` too.
  - A customer's comment on a `RESOLVED` ticket doesn't reopen it.
- Why:
  - The customer should know why their ticket moved, so public is the useful default.
  - "Closed" is easy to explain when it has no exceptions, and reports can rely on a closed ticket staying as it is. A new problem is a new ticket.
  - The agents' list sorted by `updatedAt` shows where something happened, and a colleague's note is something.
  - Most comments on a resolved ticket say "thank you". Reopening is one click and stays a decision.
- Trade-offs / alternatives: a customer who knows the API can see from `updatedAt` that something happened on their ticket without a visible comment, but not what. A second timestamp for the team would hide that and make every list more complicated. And somebody who writes "still broken" on a resolved ticket without reopening it depends on an agent reading it.

## D48: Comment counts come from one query per page (2026-12-07, task H-013)

- Decision: `commentCount` is not stored. After loading a page of tickets, one `GROUP BY` query counts the comments of all its tickets, without the internal ones if the caller is a customer.
- Why: a count per ticket would be one more query for every row (N+1). Now a page costs four statements, with 5 tickets or with 100, and `TicketListPerformanceTest` checks that.
- Trade-offs / alternatives: counter columns on the ticket would be faster to read, but I would need two of them (all and public), and each place that adds a comment has to keep them right. A subquery in the entity (`@Formula`) can't know who is asking.

## D49: The history of a ticket writes itself (2026-12-08, task H-014)

- Context: every change of a ticket must leave an event, in the same transaction. Later features will change tickets too, and none of them should be able to forget it.
- Decision:
  1. The methods of `Ticket` that change something also note what happened. They need the actor as a parameter, so the compiler asks for it.
  2. `TicketChangePublisher`, a JPA entity listener, publishes these notes as Spring events each time Hibernate has written a ticket or a comment (`@PostPersist`, `@PostUpdate`).
  3. `TicketEventRecorder`, a normal `@EventListener`, inserts the rows with JDBC on the same connection. Hibernate is in the middle of a flush at that point, so saving another entity is not allowed there.
- Why not the usual ways:
  - Spring Data's `@DomainEvents` are published when somebody calls `save`. Hibernate also writes changed entities that nobody saved, so one forgotten `save` would lose the event without an error.
  - `@TransactionalEventListener(BEFORE_COMMIT)` runs before Hibernate's last flush. An event from that flush comes too late and is dropped. I tried it: `aChangeThatNobodySavedExplicitlyIsRecorded` fails.
- What is guaranteed:
  - A change and its event are saved together or not at all. Tests check both directions: a rollback removes the event, and an event that can't be written stops the change.
  - `Ticket` remembers its audited values from the last read or write. If one of them is written and no change was noted, saving fails and everything is rolled back. This also covers a ticket that was loaded in one transaction and saved in another: JPA copies its columns to a new object, but not the notes. Without the check that event was lost silently.
  - `TicketAuditGuardTest` fails when `Ticket` gets a new field or a new method that nobody has thought about, and when a method changes an audited field without its event.
  - `TicketEventApiTest` fails when there is a new endpoint that changes tickets and nobody has shown that it leaves a trace.
- What is not guaranteed: SQL that updates `tickets` past the entity leaves no event. The guard test searches the source code for such queries, but a text search can be fooled, and it doesn't see what somebody types into `psql`. A job that changes many tickets has to load them and change them one by one.
- Trade-offs / alternatives: database triggers would catch plain SQL as well, but they don't know who is logged in, and the rules would live in two places. Comparing every ticket with a copy of its old state (as Hibernate Envers does) needs no notes in the methods, but it stores whole rows instead of a readable history.

## D50: What the events say (2026-12-08, task H-014)

- Decision:
  - One event per fact. Starting a free ticket is `STATUS_CHANGED` and `ASSIGNED`; an escalation is `ESCALATED` and `PRIORITY_CHANGED`. So all changes of the priority are found under one type, whatever caused them.
  - When the customer's answer moves a waiting ticket back to `IN_PROGRESS`, the actor is the customer. They caused it, and "system" would hide that. The system is the actor only when nobody did anything, such as closing a ticket after some days.
  - People and categories are stored as text, `Ravi Shah (#3)`. The name is readable without another query and stays as it was; the id still works after a rename.
  - Edits of title and description are recorded as `FIELDS_CHANGED`, a type I added, with the names of the fields only. No event ever holds text from a ticket or a comment.
  - `actor_role` is stored, as with comments (D45). `actor_id` is `ON DELETE RESTRICT`: with `SET NULL`, a deleted person's actions would look like the system's. Users are disabled, not deleted, so this never gets in the way.
- Why no texts: they can hold personal data, and a copy in the history would be a second place to protect and clean up.
- Trade-offs / alternatives: the old title or description can't be looked up after an edit. Customers can only edit while the ticket is `OPEN`, before anybody works on it. Tickets from before this task have no earlier events; I didn't invent them, because nobody knows who created those tickets.

## D51: Customers can't read the history (2026-12-08, task H-014)

- Decision: agents and admins only. The customer of the ticket gets a `403`, everybody else's ticket is the usual `404`, as with assigning (D41).
- Why: the history shows internal comments, every assignee and what the team did with the priority. A filtered version for customers would be a second set of rules, and the ticket and its comments already tell them what they need.
- Trade-offs / alternatives: a `404` for the customer's own ticket would hide that a history exists, but they can see that ticket, so "not found" would only confuse.

## D52: How missed deadlines are found (2026-12-08, task H-015)

- Decision:
  - A job runs every minute. It searches for ids of active tickets with a missed deadline, 100 at a time in the order of the id. Then it handles each ticket in a transaction of its own.
  - It loads the ticket with `FOR UPDATE SKIP LOCKED` and checks everything again. Between the search and the change somebody may have answered it.
  - A deadline is missed from its exact moment on, the same rule as for removing a mark (D42). `SlaCalculator` holds it.
  - An answer that comes too late sets the mark itself, in the request of the agent. So does leaving the active states, by resolving or cancelling. The event has no actor: nobody "did" the breach.
- Why:
  - One transaction per ticket keeps the history complete (D49), and one broken ticket doesn't undo the others. The id always moves on, so a ticket that fails every time can't block the ones after it.
  - With `SKIP LOCKED` a job never waits for a person. The ticket is still there a minute later.
  - The job looks for unanswered tickets, so it would never find one that was answered late between two runs. Comparing `firstRespondedAt` with the due time afterwards doesn't work either: the due time can have changed since.
- Trade-offs / alternatives:
  - A mark can come up to a minute late. An agent whose request hits the same moment as the job gets a `409` and tries again (D43).
  - A reopened ticket keeps its due times, so it can be marked right after it is reopened, even if the first solution was in time. The clock runs from creation to a solution that holds. Stopping it while a ticket is resolved would be fairer and needs a second set of times.
  - An agent who lowers the priority after a missed deadline, but before the next run, gives the ticket a new deadline. The old one then leaves no event.
  - Tickets that were answered or finished late before this task get no mark. There is no real data yet, so I didn't correct old rows.
  - I first added indexes on the two due times. With 200,000 tickets PostgreSQL ignored them and read the whole table, about 106 to 136 ms. One small index on the ids of active tickets brings it to about 3 ms.

## D53: A missed deadline raises the priority, apart from the customer's escalation (2026-12-08, task H-015)

- Decision:
  - Each missed deadline raises the priority by one level, up to `URGENT`. A ticket has two deadlines, so this happens at most twice, unless an agent moves a deadline back into the future by lowering the priority.
  - It doesn't set `escalatedAt`. The customer can still escalate once.
  - Both due times are counted again from `createdAt` (D42), but the raise never makes one later.
  - A late answer or solution only sets the mark. The priority stays.
  - A resolved or closed ticket keeps its due times and marks when its priority changes. This is new: until now a `RESOLVED` ticket got new due times.
- Why:
  - The customer's escalation says "this matters to me". The team being late must not take that away from them.
  - If a relaxed policy could move the due time into the future, D42 would remove the mark. The ticket would then be marked and raised again for the same deadline.
  - Raising the priority is there to get somebody's attention. When an agent is answering, it has that.
  - The marks of finished tickets will feed the reports. Changing a priority later must not rewrite them.
- Trade-offs / alternatives: an escalation can make the second deadline late at once, because a higher priority has less time. It is then marked in the same run. Raising only once per ticket would be calmer, but a ticket that is ignored for days should not stop at the second level. If the priority of a resolved ticket changes and the ticket is reopened, it keeps the old due times until the next change.

## D54: Closing resolved tickets (2026-12-08, task H-015)

- Decision:
  - Once an hour, `RESOLVED` tickets are closed when `resolvedAt` is `ticket.auto_close_days` or more ago. The step goes through the state machine as `SYSTEM`.
  - When the customer commented after `resolvedAt`, whatever they wrote, the ticket is not closed until the team has answered with a public comment. The days then count from that answer. (Changed on the same day: at first such a ticket never closed by itself.)
  - The customer gets a public comment that says why. It has no author and the source `SYSTEM`, so V12 allows comments without an author, but only for that source.
- Why:
  - A comment doesn't reopen a ticket (D47). Closing over "still broken" would be the worst answer we can give. The lock makes sure: a reply that is being saved during the run is never closed over.
  - A closed ticket can't be reopened, so the customer should know what happened and what to do next. A comment is where they look, and an invented "System" user would show up in user lists and could be given a role.
  - Hourly instead of daily: a ticket that was busy waits an hour, not a day.
- Trade-offs / alternatives: a "thank you" also keeps a ticket from closing until somebody answers it. With my first rule only the customer or an admin could end such a ticket, because agents can't close one. Any public comment of the team counts as an answer, also "we'll look into it"; an agent who sees that the problem is back should reopen the ticket. A comment that arrives just before an agent clicks "resolve" is older than `resolvedAt`, so it doesn't keep the ticket open, even if the agent had not seen it. With the defaults the customer has 3 days to reopen, not the 7 of `ticket.reopen_window_days`, because the ticket is closed by then.

## D55: One instance, no lock between servers, no extra metrics (2026-12-08, task H-015)

- Decision:
  - The jobs assume one running instance. There is no distributed lock. On one instance Spring starts a scheduled method again only after it has ended. A flag in `TicketBatch` does the same for a run that is started in another way.
  - A query that gets no answer for 5 minutes fails (`socketTimeout`). The driver would wait forever, and a job that hangs never starts again.
  - Every run writes a summary line to the log: at `INFO` when it found something, at `DEBUG` when not.
  - No counters of my own in Micrometer.
- Why:
  - The app runs on one server. With two, both would do the same search, but the row lock and the second check already keep a ticket from being handled twice. What is lost is work, not data.
  - Spring Boot already times every scheduled method (`tasks.scheduled.execution`). Only `health` and `info` are reachable over HTTP, so nobody could read more counters. The numbers that matter, such as how many tickets are late, are in the database, where the reports will use them.
- Trade-offs / alternatives: with several instances I would add ShedLock, which stores in a table who runs a job at the moment. If the app is down, deadlines are marked after the next start, with that later time in the history.

## D56: Notifications are written after the commit, in the background (2026-12-08, task H-016)

- Decision:
  - `TicketActionCollector` gathers all changes of one ticket in one transaction into one `TicketAction`. A listener gets it after the commit and hands it to a thread of its own (`@Async`). Emails have a second thread.
  - `TicketChange` got one new field, `assigneeId`: who has the ticket after the change. It stays inside the `ticket` package. Other packages see only `TicketAction`.
  - Whatever fails is logged with the ticket and lost. Nothing is thrown back.
  - The same action twice tells nobody twice. Person, ticket, type and time are unique together in the database, and an email only goes out for a row that was really inserted.
- Why:
  - After the commit, a change that is rolled back is never announced. On another thread, a slow or broken mail server can't hold up or undo what a person did.
  - One action often makes several changes (D50). Resolving a late ticket with a note makes three. One by one they would be three notifications, and the one about the deadline has no actor, so the agent would be told about their own action.
  - With one thread for both, a slow mail server would also delay what people see in the app.
- Trade-offs / alternatives:
  - The queues are in memory, 10,000 places each. When the app stops, they get 10 seconds each; what is left then is lost. An outbox table, written in the same transaction, would lose nothing. It needs a job that empties it and cleans up, which is too much for messages whose content is on the ticket anyway.
  - A container must get more than 20 seconds to stop, or it is killed before the queues are empty.

## D57: Who is told what, and what is worth an email (2026-12-08, task H-016)

- Decision: the rules are in one class, `NotificationRules`, and as a table in [`API.md`](API.md#who-is-told-what).
  - One action, at most one notification for each person, the most important one. Never for whoever did it.
  - An email is for what needs an answer, a decision or a look now: resolved, waiting, a reply, closed by an admin, assigned, escalated, deadline missed, reopened. Started, assigned (for the customer), priority raised, closed by itself and internal notes are only in the app.
  - Admins hear about every escalation by a customer, but about missed deadlines only when nobody else can act.
  - Messages have names and the ticket number, no title and no text of a comment.
- Why:
  - Too many emails teach people to ignore them. The automatic closing gets none because the email about the solution came before it.
  - People keep their notifications when they lose access to a ticket, for example an agent who becomes a customer. So a notification must not hold anything they could no longer read. The title is only in the email.
- Trade-offs / alternatives:
  - A customer's reply on a ticket that nobody has tells nobody. It is in the queue; telling every agent would be noise.
  - A late answer on a ticket that nobody has still tells the admins about the missed deadline.
  - Whoever loses a ticket to a colleague is not told, and a customer gets nothing when the team creates a ticket for them.

## D58: How emails are sent (2026-12-08, task H-016)

- Decision:
  - Off by default, on in the `dev` profile, where Mailpit catches them. In production `MAIL_ENABLED=true` needs `MAIL_HOST`, `MAIL_FROM` and `APP_BASE_URL`, or the app doesn't start.
  - Each email is plain text and HTML, from two templates in `NotificationEmail`. Names and titles are escaped for HTML, and line breaks in them become spaces.
  - Only a failed connection is tried again, after 2 and after 6 more seconds.
  - The log has the id of the person, and the answer of the mail server with the addresses removed.
  - The mail server is not part of `/actuator/health`.
- Why:
  - Without a connection the email was surely not sent. After any other failure it may have arrived, and a second try could send it twice; or the server refused it and would do so again.
  - People choose their own names and titles. Without escaping, a title could put its own link into an email from us.
  - If health included the mail server, a hosting platform would restart a working app because of it.
- Trade-offs / alternatives: a server that says "try again later" gets no second try; such servers often mean minutes, not seconds. Thymeleaf would be nicer for many templates, but for two short texts it is one more dependency.

## D59: What the numbers in the reports mean (2026-12-08, task H-017)

- Context: "how many tickets", "how fast" and "how often too late" can each be counted in several ways, and the answers differ.
- Decision:
  - Volumes by status, priority and category, and the breach rate, look at the tickets created in the period. Everything that happened (resolved, closed, first responses, escalations) counts in the period in which it happened.
  - "Resolved" means `resolvedAt` lies in the period. Only the solution that holds counts, because reopening clears that time.
  - Cancelled tickets (closed without a solution) get a number of their own. With it, backlog at the start + created - resolved - cancelled = backlog at the end.
  - A deadline counts for the breach rate when it was met or missed. Tickets that still have time, and tickets cancelled in time, are left out.
  - Closing an `OPEN` ticket is no answer. D44 saves it as a first response when an admin does it; the reports leave it out, also when the admin adds a note.
  - Response and resolution times have an average and a median (`percentile_cont(0.5)`).
  - Without any data the times and percentages are 0, not null. The count next to them says whether there was something to measure.
  - A ticket counts for the person who has it. The list has all active agents and admins, also those with zeros.
- Why:
  - If the breach rate only looked at resolved tickets, the worst ones, which nobody ever solved, would not be in it. If it looked at all tickets, new ones that still have time would make it look better than it is.
  - Speed by creation date has the opposite problem: last week's slow tickets are not solved yet, so last week would always look fast.
  - One ticket that waits over a holiday can double an average. The median shows what is typical. I show both, because the gap between them says that a few tickets went wrong. `percentile_cont` takes the middle between two values; `percentile_disc` would pick the lower one.
  - If closing counted as an answer, 40 spam tickets closed within two minutes would turn a breach rate of 50 % (5 of 10) into 10 %. Both times are set in the same moment, so the query can tell them apart.
  - The breach marks decide what was late, not a comparison with the due times, because those change with the priority (D52).
- Trade-offs / alternatives:
  - A reopened ticket changes the numbers of the past: yesterday's "resolved" goes down by one, and the backlog up. Counting from the history would keep them fixed, but it would praise solutions that didn't work, and tickets from before D49 have no history.
  - The breach rate of the last few days is a little too good, because quick solutions are known earlier than missed deadlines.
  - An agent who hands over a ticket just before it is solved gets nothing for it.
  - 0 for an average of nothing is easy for a chart but must not be read as "at once". Null would be stricter.

## D60: Periods include their start but not their end, and days are UTC days (2026-12-08, task H-017)

- Decision:
  - `from` and `to` are moments with a time zone, as in the ticket list (D37). `from` is included, `to` is not.
  - Default: today and the 29 days before. At most 366 days.
  - The trend uses UTC days, and weeks that start on Monday. Its first and last bucket are cut off at the ends of the period.
- Why:
  - Two periods next to each other never count a ticket twice and never lose one.
  - The default starts at midnight. "30 times 24 hours ago" would start the chart with a part of a day, which looks like a dip.
  - Because the ends are cut off, the buckets add up to the summary of the same period.
- Trade-offs / alternatives: a day in India starts at 18:30 UTC, so a ticket from the early morning there counts for the day before. The summary can already be asked for local days. For the trend, a later version can take a time zone; `date_trunc` has a parameter for it, and the Java code that builds the buckets would need it too.

## D61: Reports are counted in the database, on one snapshot (2026-12-08, task H-017)

- Decision:
  - Plain SQL with `JdbcClient`, about one query for each part: 11 for the summary, 2 for the trend, however many tickets or agents there are.
  - Each report runs in a `REPEATABLE READ` transaction.
  - The trend counts the backlog once, at the start, and then adds and subtracts what each bucket changed. Java fills the days without tickets.
  - One new index: escalation events by time.
- Why:
  - JPQL has no `percentile_cont`, and Hibernate would add nothing here: nothing is loaded or changed.
  - By default every query in PostgreSQL sees what was committed until it starts. A ticket that arrives between two queries would be in "created" but not in "by status". `ReportSnapshotTest` stops a report halfway, adds a ticket and checks this; it fails without `REPEATABLE READ`. Nobody has to wait for a report, because reading takes no locks that block changes.
- Measured in a separate database, for the last 30 days of two years:

  | | 20,000 tickets | 200,000 tickets |
  |---|---|---|
  | Main queries together, no new index | 46 ms | 347 ms |
  | Escalations, without and with the new index | 9 ms, 0.04 ms | 71 ms, 0.1 ms |
  | Main queries together, with four more indexes on `tickets` | | 26 ms |

  The index on escalations has 0.3 MB for 1.2 million events, and other events don't touch it. The four on `tickets` (resolved, closed, first response, end of work) made an update of 5,000 tickets about 10 % slower. Reports are opened a few times a day and one organization is far from 200,000 tickets, so I left them out.
- Trade-offs / alternatives: one large query with `GROUPING SETS` would read the tickets fewer times, but I could not explain it as easily. Storing daily totals would be faster still, and they would be wrong after every reopened ticket.

## D62: The database refuses impossible ticket times (2026-12-09, task H-018)

- Decision: three check constraints say that a ticket can't be answered, resolved or closed before it was created. The same migration (V15) first repairs old rows, from the ticket's history where there is one, otherwise with the creation time.
- Why:
  - The reports showed a negative resolution time. The application was right: I had moved `resolved_at` back by hand to test auto-closing, as my own development guide said, and left `created_at` where it was.
  - A rule that only the Java code follows doesn't protect against SQL by hand, an import or a future bug. Wrong numbers in a report are hard to notice; a refused update is not.
  - The history has the real times, so the repair restores them instead of guessing. It only looks at impossible rows: a time that was moved by hand but is still after the creation stays as it is.
- Trade-offs / alternatives:
  - The constraints only compare with `created_at`. "Closed after resolved" would be wrong for cancelled tickets, and "answered before resolved" for tickets from before D44.
  - Adding a check reads the whole table while it is locked. With a few thousand tickets that takes milliseconds; a big table would use `NOT VALID` and `VALIDATE CONSTRAINT`.

## D63: Demo tickets are replayed through the real rules (2026-12-09, task H-018)

- Decision:
  - `demo/tickets.yml` tells the story of each ticket: who did what, how long after its creation. `PastTicket` plays it with the same `Ticket` methods and the same state machine as the API, at times in the past, and also does what the scheduled jobs would have done.
  - The result is written with JDBC in four batches, in one transaction.
  - It exists only in the `demo` profile and runs once: not when a demo account exists, and not when the database already has tickets.
- Why:
  - Statuses, missed deadlines, history and comments always fit together, because nobody types them in. A story that breaks a rule fails in a test.
  - Through the API it would need more than 300 calls, and everything would have happened today. Saving entities with Hibernate would send notifications and emails about things that never happened.
  - It runs after the seeder of the first admin. The other way round, the demo admin would count as the first admin and the real one would never be created.
  - Recent tickets are "5 hours ago" and not "at 10:00", so the demo looks the same at any time of the day. A test replays it for every half hour.
- Trade-offs / alternatives:
  - The data gets older after the first start. A public demo needs a reset from time to time.
  - SQL inserts would be shorter, but 84 tickets with 670 history rows can't be kept consistent by hand.
  - If two instances start at the same moment on an empty database, the second one fails on the unique emails and has to start again. I run one instance.

## D64: Demo passwords: defaults only for local use, and none of them opens the real admin account (2026-12-09, task H-018)

- Decision:
  - One password for each role, from `DEMO_ADMIN_PASSWORD`, `DEMO_AGENT_PASSWORD` and `DEMO_CUSTOMER_PASSWORD`. Only the `dev` profile has defaults. Elsewhere the app doesn't start the demo without them, and it refuses the admin's default, because that one is in the public repository.
  - All three and `ADMIN_PASSWORD` must be different.
  - Only the customer and agent passwords are meant to be published. Since H-020b the README publishes them next to the live address, which is what "meant to be published" was always for. Two consequences are accepted on purpose: they are now in the repository's history, so rotating one leaves the old value readable in an old commit - harmless, because it was public the whole time - and rotating one means changing it on the service *and* in the README, or the demo stops letting visitors in. `render.yaml` still asks for all four rather than writing any of them down, so there is one rule there instead of two. Publishing them used to make the trade-off two bullets down everybody's, because anyone who could read the README could change a shared account's password. Since H-021 they cannot: the seeded accounts' passwords are fixed and the attempt is refused (D77), so the README no longer needs to warn that signing in may stop working.
  - The addresses end with `.example`, which nobody can register, so no email can reach a stranger.
- Why: visitors should click around without signing up, but an admin can disable accounts and change settings for everybody. If one password were used twice, publishing it for agents would give away the admin as well.
- Trade-offs / alternatives:
  - A visitor can write nonsense into tickets, which resetting the demo database fixes. Changing the password of a shared account was the other half of this and is no longer possible (D77).
  - The defaults for agents and customers may be used on a public demo. They are published anyway, and the login examples in Swagger UI work with them.
  - Whoever starts `dev,demo` on a public server still has an admin account with a known password. The `dev` profile is not for servers.

## D65: Base images are pinned to an exact version and its digest (2026-12-09, task H-019)

- Context: the Dockerfile has to produce the same runtime today, in CI, and on a hosting platform in six months.
- Decision: both stages name an exact Temurin build, `eclipse-temurin:21.0.13.1_2-jdk-alpine-3.24` and `...-jre-alpine-3.24`, each followed by its `@sha256:` digest. A JDK (with a compiler) builds, a JRE (without one) runs. I update the two lines together when a new Java 21 patch comes out.
- Why:
  - A tag can be moved to different content. A digest cannot, so "it worked yesterday" keeps meaning something, and an attacker who takes over a tag does not get into my image.
  - Writing the version next to the digest keeps the line readable: the digest alone says nothing about which Java it is.
  - Temurin is the same build CI uses for the tests, and the Alpine variant is the smallest one Temurin publishes.
  - The build stage needs a compiler and Maven, the finished image does not. Shipping a JDK would add about 100 MB and a compiler that nothing uses.
- Trade-offs / alternatives:
  - Digests have to be refreshed by hand (or by Dependabot, which does understand Docker). A floating `21-jre-alpine` would update itself, and would also change the runtime under me without a commit.
  - Alpine uses musl instead of glibc. Temurin builds and tests its Alpine images for it, and this application has no native libraries, so the difference is invisible here. For a native dependency I would move to the `-noble` variant.
  - `jlink` could cut the image by a third, but it means listing the Java modules a reflective framework needs. One missing module fails at runtime, not at build time. 136 MB to download is not worth that risk.

## D66: The jar ships in four layers, and tests do not run in the image build (2026-12-09, task H-019)

- Context: a Spring Boot jar is one 66 MB file. Copied as one file, every code change rewrites all of it, so every deploy pushes and pulls the whole 66 MB for a change of a few lines.
- Decision:
  - The build stage runs `java -Djarmode=tools -jar application.jar extract --layers`, and the runtime stage copies the four results (dependencies, loader, snapshot dependencies, application) with four separate `COPY` lines, least-changing first.
  - Before that, the build copies `pom.xml` and the Maven wrapper **alone** and downloads the dependencies, so a code change does not download them again.
  - The image build does not run the tests.
- Why:
  - Measured on this project: a cold build takes 168 s, a rebuild after a one-line code change 45 s, and only the application layer (0.45 MB of 66.6 MB) is written again. Everything else comes from the cache.
  - CI already runs the full `./mvnw -B verify` on every pull request and on `main`, so tests in the image build would only make every deploy twice as slow. The integration tests also start PostgreSQL with Testcontainers, which needs a Docker daemon that a Docker build does not have.
  - `-Djarmode=layertools` is what Spring Boot 2 and 3 used; Spring Boot 4 replaced it with `jarmode=tools ... extract`. I checked the current Spring Boot reference and ran it on this project's jar.
- Trade-offs / alternatives:
  - An image built from untested code is possible in principle. In practice the only route to `main` is a pull request with a green `ci-ok`, and a separate CI job builds the image on every backend change.
  - `dependency:go-offline` does not fetch quite everything, so the package step still downloads a few plugin artifacts. It is cached all the same.
  - Spring Boot's own `spring-boot:build-image` (buildpacks) would do the layering for me, but produces a bigger image and hides what is inside. A Dockerfile I can read line by line is worth more here.

## D67: The container runs as a user that is not root and cannot write its own code (2026-12-09, task H-019)

- Decision: the image creates `helpdesk` (uid 10001) with `-s /sbin/nologin` and no home directory, and switches to it with `USER` before the entrypoint. The application files stay owned by root and world-readable, so the running process can read them and not change them. CI fails if the image ever declares root or starts a process as uid 0.
- Why:
  - Inside a container, root is still root: with a container escape or a mounted volume it is the host's root. A normal user limits what a break-in through the application can reach.
  - The application needs no write access anywhere except `/tmp`, so giving it none closes the simplest way to plant code that the next restart would run.
  - No login shell means the account is useless to anyone who finds a way to run `su helpdesk`.
  - A check in CI is worth more than a comment: a `USER` line is easy to drop in a later edit, and nothing else would notice.
- Trade-offs / alternatives:
  - A port below 1024 would need root. The application listens on 8080, so this never comes up.
  - A fixed uid (10001) matters when a volume is mounted: the numbers have to match on both sides. Nothing is mounted today.
  - A read-only root filesystem would go one step further. It needs a writable `/tmp` mount and more compose configuration than it buys at this size, so I left it for later.

## D68: Containers log to standard output, never to a file (2026-12-09, task H-019)

- Decision: the `prod` profile configures no log file. Logs go to standard output as plain text, with colour codes switched off. Whoever runs the container (Docker, the hosting platform) collects them.
- Why:
  - A container can be replaced at any moment, and a file inside it disappears with it. The log of the start that failed would be exactly the log I lost.
  - A file inside a container also needs a writable directory, which contradicts the read-only application directory above, and nobody rotates it, so it fills the disk.
  - `docker compose logs backend`, a platform's log viewer and a log service all read standard output. One mechanism, no configuration.
  - Colour codes are escape characters. A terminal shows colours; a log viewer shows `[32m`.
- Trade-offs / alternatives:
  - Plain text, not JSON. A person reads this log, and the platform shows plain text well. Spring Boot can write structured logs with one property (`logging.structured.format.console`), which is the change to make when a log service that parses JSON is added.
  - Without a log service, stopping a container loses its log. For a demo deployment that is acceptable; it is the reason the platform's own log viewer is the place to look.

## D69: The container checks its own health, and `/actuator/health` stays public (2026-12-09, task H-019)

- Context: Docker and every hosting platform want to ask "is this instance working?". H-021 locks down the actuator endpoints.
- Decision:
  - The image has a `HEALTHCHECK` that asks `http://127.0.0.1:${SERVER_PORT}/actuator/health` every 15 seconds and requires `"status":"UP"` in the answer, not just an HTTP status. It starts counting failures only after 90 seconds, which covers the JVM start and the migrations.
  - `GET /actuator/health` stays reachable without a token. H-021's lockdown covers the other endpoints.
- Why:
  - The endpoint only answers `{"status":"UP"}`: `show-details: never` is already set, so it never says which component is down, which version runs, or anything about the database. There is nothing there to protect.
  - Something outside the application has to be able to ask, and it has no account. A token in the health check would be a secret in the image, which is worse than a public status.
  - Checking the body and not only the status code matters: Spring answers `503` with `"status":"DOWN"` when the database is gone, but a reverse proxy or a half-started server can return `200` with something else entirely.
  - The check uses `SERVER_PORT`, the environment-variable name of Spring's own `server.port`, so one variable moves the application and its health check together.
  - It talks to `127.0.0.1` inside the container, so it works even when nothing outside can reach that port.
- Trade-offs / alternatives:
  - If a later task decides health must be authenticated, the answer is `management.server.port`: the actuator then listens on a second port that is not published outside the container, and the health check uses that one. I did not do it now because it splits the Spring Security setup over two contexts for no gain today.
  - A health check in Java (`java -cp ... HealthCheck`) would avoid relying on `wget`, but starting a JVM every 15 seconds on a 512 MB instance costs more than the whole check is worth. Alpine's `wget` is part of the base image.
  - `/actuator/health/readiness` would be the more precise probe for a platform. Docker has one health state, so the overall status is the right thing here.

## D70: A missing setting stops the start, with one message naming all of them (2026-12-09, task H-019)

- Context: in a container nobody watches the log. An application that starts half-configured fails later, somewhere else: an unresolved `${DB_URL}` turns into a connection attempt to the literal text `${DB_URL}`, and a missing signing key only breaks the first login.
- Decision:
  - `RequiredSettings` runs on `ApplicationPreparedEvent`, after every file and environment variable has been read and before the first bean exists. It collects everything missing (the signing key always; the database url, user and password for every start that is **not** `dev` or `test`) and throws `MissingSettingsException` naming all of them at once.
  - `application.yml` has no default for the database at all. The values that match `docker-compose.yml` moved into `application-dev.yml` and the test profile.
  - `MissingSettingsFailureAnalyzer`, registered in `META-INF/spring.factories`, turns that into Spring Boot's "APPLICATION FAILED TO START" block with a description and an action, and leaves the stack trace to debug logging.
  - It is registered in `HelpdeskApplication.main`, so every real start has it and tests do not.
  - No value of a setting is ever in the message.
- Why:
  - Naming all of them at once means one restart instead of four. On a hosting platform each restart is minutes.
  - An unresolvable placeholder counts as "no value", which replaces Spring's `Could not resolve placeholder 'DB_URL'` with a sentence that says what `DB_URL` is for.
  - The profile condition is "not development", not "is `prod`", and the unsafe defaults are gone from the shared file. Either on its own leaves the same hole: a server started with `SPRING_PROFILES_ACTIVE=production`, or with an empty value, loads neither `application-prod.yml` nor the check, and would have connected to `localhost:5432` as `helpdesk`/`helpdesk` — or, if something answers there, run Flyway against it. A review raised the profile name; the defaults were the half of it that the condition alone would not have fixed.
  - The stack trace of a setting that was never set says nothing. The 17 lines of Spring frames pushed the useful sentence off the screen.
  - A listener added in `main` and not a bean: the event happens before beans exist, and tests bring their own settings and must not depend on the developer's environment variables.
- Trade-offs / alternatives:
  - The list of required settings is in one more place besides the configuration files. A test checks the list for `dev`, `test`, `prod`, `production`, `prod-eu`, `staging` and no profile at all, and a guard test checks that `main` still registers the check.
  - Starting the jar with no profile now fails instead of quietly using the development database. That is the point, but it does mean `java -jar` needs `--spring.profiles.active=dev` locally, which the development guide says.
  - Settings whose *contents* can be wrong (a signing key that is not base64, a weak admin password, mail switched on without a host) are still checked where they are bound, by the classes that know the rules. Those messages were already clear; this check only covers "no value at all".
  - Spring Boot's `@Validated` on properties could do some of it, but not for `spring.datasource.*`, which is Spring's own, and not before the datasource bean is built.

## D71: Emails stay switched off on the deployment, and notifications carry the demo (2026-12-13, task H-020)

- Context: the backend sends an email for the things people need to know about a ticket, and writes the same thing as a notification inside the app. The free plan I deploy on blocks outbound connections to the SMTP ports (25, 465 and 587) altogether. Port 25 stays blocked on every plan there.
- Decision:
  - `MAIL_ENABLED=false` on the deployment, written into `render.yaml` with the reason next to it, and declared again in `application-prod.yml` so reading that one file tells you emails are off.
  - Nothing about notifications changes: they are written in the same transaction as the change they describe, and `/api/v1/notifications` serves them.
  - `NotificationMailer.send` already returned immediately when emails are off. I added a test that proves it at the socket: a mail server is listening on a real port, and with emails off nothing ever connects to it — plus the mirror test, that the same listening socket *does* see a connection when they are on, so the first test cannot pass by accident.
  - Two documented ways back: a paid instance (ports 465 and 587 open, then `MAIL_ENABLED=true` and the `MAIL_*` settings, no code change), or a provider that takes email over HTTPS, which needs a sender of our own and is therefore a task.
- Why:
  - A blocked port does not refuse a connection, it swallows it. Every notification would hold the mail thread for the five-second connect timeout and then log a failure, so the log would be mostly noise and the queue would run minutes behind.
  - The demo has no real inboxes to send to anyway: every demo address ends in `.example`, which nobody can register.
  - Mail is deliberately not part of `/actuator/health` (D69), so a mail outage never gets the service restarted. That only helps if "no mail" is a state the app is happy in, which this makes true by design rather than by luck.
  - Testing the switch at the sender proves the method returns early. Testing it at the socket proves the thing that actually costs money and time — the connection — never happens. The first is what the code says; the second is what the platform sees.
- Trade-offs / alternatives:
  - A visitor who resolves a ticket gets no email. For a demo that is honest: there is nobody to email.
  - A free SMTP provider would not help, because the block is on the port, not the provider.
  - An HTTPS provider (SendGrid, Mailgun, Postmark, SES) would work on the free plan, and is the right answer the day this stops being a demo. It is a new sender, a new secret and a new failure mode, which does not belong in a deployment task.
  - I could have left `enabled` to the default in `application.yml` alone. Writing it in the production profile as well is one duplicated line that answers "does the live site send email?" without reading two files.

## D72: The port comes from the platform, and the image fixes none (2026-12-13, task H-020)

- Context: hosting platforms choose the port themselves, pass it in `PORT`, and then scan for something listening there. If nothing is, the deploy fails with "no open ports detected" even though the application started perfectly.
- Decision: `server.port: ${PORT:8080}` in `application.yml`. The image no longer sets `SERVER_PORT` at all, and its health check works the port out the same way the application does: `${SERVER_PORT:-${PORT:-8080}}`.
- Why:
  - `SERVER_PORT` is the environment-variable spelling of `server.port` itself, so Spring reads it with no help from any file — and, being a real environment variable, it beats anything written in one. The image's old `ENV SERVER_PORT=8080` would therefore have silently won against `${PORT:...}`, and the application would have listened on 8080 while the platform looked at 10000. Removing that line is the actual fix; the placeholder on its own would not have worked.
  - The order that leaves is the one I want: `PORT` is the platform's choice, `SERVER_PORT` is mine, and mine wins. `ServerPortTest` pins all four cases (neither set, `PORT`, `SERVER_PORT`, both) against a real environment, so relaxed binding is exercised and not imitated.
  - One image then serves any port, which is what makes it the same image locally, in compose and on the platform.
- Trade-offs / alternatives:
  - `EXPOSE 8080` now only documents the local default. It never opened anything by itself, so nothing is lost.
  - I could have told the platform to use 8080 instead. That works on this one and not on the next, and it means remembering a setting that has a standard name.
  - The health check line is shell, not a list, so the `${...:-...}` fallbacks work. That was already the case.

## D73: The direct connection, not the pooled one, and a pool that holds nothing while idle (2026-12-13, task H-020)

- Context: the hosted database offers two connection strings, a direct one and a pooled one (the same host name with `-pooler` in it, a PgBouncer in transaction mode). It allows around a hundred direct connections on the smallest compute, suspends itself after about five minutes without a query, and is billed by the hour it is awake. The application is Hibernate over JDBC with HikariCP, running one instance with a tenth of a CPU.
- Decision:
  - `DB_URL` is the **direct** connection string. `docs/DEPLOYMENT.md` says to switch the `Connection pooling` toggle off and why.
  - The pool: `maximum-pool-size` 5 on the deployment (`DB_POOL_SIZE` in `render.yaml`), `minimum-idle` **0**, `idle-timeout` 60 s, `max-lifetime` 10 min, `connection-timeout` 30 s, `validation-timeout` 5 s, and the driver's own `connectTimeout` 20 s.
  - No `keepalive-time`.
- Why the direct connection:
  - A server-side pooler exists to share a few database connections between many clients. I have one client with at most five connections against a limit of about a hundred, so it solves a problem I do not have, and adds a hop.
  - Transaction mode is not transparent. `SET`, `LISTEN`/`NOTIFY`, `WITH HOLD` cursors, SQL-level `PREPARE`, session-level advisory locks and `CREATE INDEX CONCURRENTLY` stop working, and the provider's own documentation says to use a direct connection for schema migrations — which this application runs itself, on every start. Session settings such as `search_path` and `statement_timeout` also leak from one client to the next.
  - What the application does today happens to survive transaction mode: it issues no `SET`, takes no session-level locks, and its row locks (`for no key update`) are transaction-scoped. So the choice is not forced — but choosing the pooler would mean every future migration and every `SET`-like thing becoming a trap for a benefit of zero.
- Why the pool holds nothing while idle:
  - An idle connection to a database that has suspended itself is dead, and finding that out costs the next request a round trip and a replacement. Holding none means there is nothing to go stale.
  - Keeping connections warm with `keepalive-time` is Hikari's usual answer and is exactly wrong here: a ping every couple of minutes would keep the database awake around the clock and spend the free plan's hours on nothing.
  - The cost is one fresh connection on the first request after a quiet spell, which is the same request that is waiting for the database to wake up anyway. The waits are sized for that: 20 s for the driver to get a connection open, 30 s for the request to get one from the pool, and a 5 s aliveness check so a dead connection is replaced well inside that budget.
  - What that test does and does not prove, because it matters: it kills the connections of the pool the test context runs with, which is the test profile's own pool with Hikari's defaults, and shows that a dead connection is replaced inside one request. The mechanism is the same whatever the numbers are, but no test context loads `application-prod.yml`, so the numbers above are checked as settings and not as behaviour. The deployment's own pool size lives in `render.yaml`, and the test checks the relationship rather than the value: the blueprint may never ask for more than the fallback.
  - Writing `DatabasePoolTest` turned up something worth knowing: Hikari hands out a connection **without checking it** if it came back to the pool less than half a second ago. Cut the connections and ask again immediately and the query fails with `terminating connection due to administrator command`. After that window it replaces them and the query succeeds. A suspended database has been idle for minutes, so the real case is always the second one — but the test now says which case it is testing and why it waits.
- **Confirmed on the live service (2026-12-14, task H-020b).** With the application awake and the database left idle for 8 minutes - past the suspend, inside the service's own 15-minute sleep, so the database was the only thing that could have gone away - the first query answered in **0.33 s**, against 0.13-0.31 s for the requests straight after it. That first one opened a fresh connection, because the pool holds none, and it still landed inside the spread of a warm request: two tenths of a second above the quickest one measured, two hundredths above the slowest. So the design works as intended and the suspend is invisible. What the measurement cannot separate is whether the database had suspended and woke that fast, or had not suspended at all; from outside there is no way to tell, and for this decision it does not matter, because the cost is the same either way.
- Trade-offs / alternatives:
  - Five connections is a low ceiling. On one 0.1-CPU instance it is not the bottleneck; a second instance or a heavier plan would need it raised together with the database's own limit.
  - The pooler would allow thousands of clients. The day this runs several instances behind a load balancer, it becomes the right answer — and the migrations should move out of application startup first.
  - Draining the pool to zero makes the first request after an idle spell slower. On a plan where the whole service sleeps after fifteen minutes and then takes minutes to start again (D74 has the measurements), that extra second is invisible.
  - `initialization-fail-timeout` is left at its default, so a start without a reachable database fails loudly. Flyway needs the database anyway, so there is nothing to be gained by starting without one.

## D74: One JVM flag for the startup, and nothing else (2026-12-13, task H-020)

- Context: the free plan gives a tenth of a CPU and 512 MB, puts the service to sleep after fifteen minutes without a request, and starts it again on the next one. A visitor arriving after a quiet spell therefore waits for the whole application to start, which makes startup time a feature of the demo rather than a build-time detail. I measured it locally with `docker run --cpus 0.1 --memory 512m` on the same image the platform will build, profiles `prod,demo`, timing the wall clock from `docker run` to the first `UP` out of `/actuator/health`.
- Measured, one container start per run:

| Configuration | runs | wall clock to `UP` | Spring's own "Started in" | memory |
|---|---|---|---|---|
| As it was, restarting on a database already set up | 4 | 375, 417, 470, 545 s | 339-506 s | 310-324 MB |
| As it was, first start on an empty database | 1 | 442 s | 363 s | 311 MB |
| With the flag, restarting | 3 | 198, 221, 237 s | 176-212 s | 272-280 MB |
| With the flag, first start on an empty database | 1 | 247 s | 202 s | 280 MB |
| `-XX:+UseSerialGC` on its own, which is the same thing as the first row | 1 | 545 s | 506 s | 310 MB |
| With the flag and `-XX:+UseSerialGC` together | 1 | 247 s | 212 s | 272 MB |
| `spring.main.lazy-initialization=true` | 1 | 590 s | 482 s | 311 MB |
| No CPU limit at all, for scale: before the flag, then after | 2, 1 | 38, 44 s / 24 s | 33, 38 s / 19 s | 317 MB |

  Pooled, that is five starts without the flag - the four in the first row plus the `-XX:+UseSerialGC` one, which is the same configuration - spanning 375-545 s, against five with it - three restarts, one first start and the one with the redundant collector flag - spanning 198-247 s. The two ranges do not touch.

- Decision: add `-XX:TieredStopAtLevel=1` to the image's `ENTRYPOINT`. Nothing else.
- Why that flag:
  - It roughly halves the start, and the two groups do not overlap: the slowest start with it, 247 s, is still quicker than the fastest start without it, 375 s. Everything else I tried disappears into the noise.
  - The same holds at full speed, where it is not supposed to matter much: with no CPU limit the start went from 38 s to 24 s. So this is not an artefact of the limit.
  - Why it works: the JVM normally compiles a hot method twice, once with a quick compiler and again with an optimising one, and the optimising compiler runs on threads of its own. With a tenth of a CPU those threads are not free - they take the CPU that starting needs, in order to optimise methods a demo will call a handful of times. Stopping at the quick compiler spends the whole budget on starting up.
  - It also saves about 35 MB, because the optimising compiler's queues and the better code it would generate are simply not there. In a 512 MB container that is worth having.
  - The cost is a lower ceiling on sustained throughput. One instance with a tenth of a CPU never comes near that ceiling, and these requests spend their time waiting for the database rather than burning CPU. I did not measure steady-state latency, so that last part is reasoning and not a measurement - which is exactly why it is one line in the `ENTRYPOINT` and the comment above it says to delete the line if the live site feels slow.
  - Three rows of the table are the same configuration as each other, because `-XX:+UseSerialGC` provably changes nothing here (see below): the three restarts, the first start and the run with the redundant collector flag are five runs of what now ships. They are listed apart so that the pooling is visible rather than taken on trust.
- What I measured and did not keep:
  - `-XX:+UseSerialGC`: no effect, because the JVM already picks it. Under these limits `-XX:+PrintFlagsFinal` prints `UseSerialGC = true {ergonomic}` - with fewer than two CPUs the serial collector is already the default. So the run labelled with that flag was the shipped configuration under a different name, and its 545 s turned out to be the most useful number I have: together with the four runs that were not labelled with it, it shows how far apart five runs of one single configuration can drift, 375 to 545 s - 31% measured against the slow end, 45% against the fast one. Any flag whose effect is smaller than that cannot be separated from noise by one run each, which is why the decision rests on repeated runs of the one flag that mattered and not on a wide single-run sweep.
  - Lazy initialization: slower here, 590 s, and wrong in principle anyway. It puts off building beans until something asks for them, which moves failures out of startup and into whichever request trips over them first. For a public demo I would much rather a bad setting stop the deploy than greet a visitor with a 500.
  - Trimming the startup work itself: the database work looks like the obvious candidate and is not. On the measured first start the fifteen migrations took 12 s end to end, and the SQL inside them 1.8 s of that; writing the demo data took 21 s; hashing the first admin's password took 12 s. Together that is under a minute of the 247, and only the very first start pays the last two at all. That shows up as a small saving on a restart and no more: the three restarts came out at 198, 221 and 237 s against the 247 of the first start, so 10 to 49 s, which brackets the 33 s of admin and demo work they skip and sits inside the run-to-run spread anyway. The cost is the minute before it opens a database connection at all and the two minutes of Hibernate, security and API docs after it.
- What would actually fix this, and why it is not in this task: a class-data-sharing archive, which lets the JVM load classes it has already seen instead of working them out again. Two thirds of the groundwork is already here, because the image uses the extracted layered layout that CDS needs, and the documented recipe does the training run at image build time and bakes the archive into the image - so a filesystem that is thrown away between starts is no obstacle. The obstacle is that the training run refreshes the real application context, which connects to the database and runs Flyway, and the platform builds the image on its own builders where no database is reachable. Making it work means either a throwaway database during the build or a training profile whose context does not need one, and then proving the archive still covers the beans that matter. That is a task of its own, not a flag.
- **What the live platform actually does (2026-12-14, task H-020b).** The question the table above left open is answered, and the local numbers were pessimistic by a factor of at least 2.5. On the deployed service, after 18 minutes of idle - past the 15-minute spin-down, so the instance really had been stopped - the first request to `/actuator/health` answered `UP` in **87.5 s**, and **88.6 s** on a second wake measured the same way. That is the whole wait: the platform restoring the instance *and* the application starting on top of it, against 198-247 s for the application alone under Docker's hard ceiling. The two are not the same quantity, which is why the factor above is a lower bound: 87.5 s buys a restore as well as a start. Render documents the restore at about a minute on its own, which would leave the application well under half of the 87.5 s and make the real speed-up several times larger - but I measured the total, not the split, so that stays an inference and not a number. The TLS handshake finished in 0.08-0.09 s both times, so the edge was answering immediately and effectively all of it was waiting for the origin. Warm requests after that were 0.14-0.36 s. Two wakes, 18 minutes of deliberate idling each, one second apart in the result - and that tightness is itself the finding: five local starts of one single configuration spanned 375-545 s, so the platform is not only quicker but far more repeatable, which is what makes a figure like this safe to print in a guide.
  - So the platform's "0.1 CPU" is burstier than `--cpus 0.1`, which is what I suspected might be true and would not assume. The local numbers remain the right thing to have measured - they are a floor on how slow a start can be, and they are what made the JVM flag worth finding - but they are not what a visitor waits.
  - One thing the live run turned up that no local measurement would have: the **first** `/v3/api-docs` after a fresh start took **13.6 s**, and 13.0 s after the second wake, against 0.26-0.4 s warm. That is springdoc building the OpenAPI document for the first time, not the database, and it is paid once per start by whoever asks first. Worth knowing because Swagger UI is the first thing the demo invites a visitor to open.
- Trade-offs / alternatives:
  - The numbers in the table come from Docker's hard `--cpus 0.1` ceiling, which is stricter than this platform (see the live measurement above). They stand as the controlled comparison the flag was chosen on - same image, same limits, one variable - and not as a prediction of the live wait.
  - The platform's own documentation says a sleeping free service takes about a minute to come back. That is the platform bringing the instance back; the application then has to start on top of it, and that is the number above. I have written both down separately wherever the guide mentions waking up, rather than quoting the friendlier one.
  - Paying for an instance that never sleeps removes this problem instead of shrinking it, and is the right answer the day this stops being a demo.

## D75: Resetting the demo is a file you run against the database, not a button (2026-12-13, task H-020)

- Context: the demo is two months in the life of an invented institute, seeded once. It ages, and visitors leave their own tickets and changed passwords behind. It needs to go back to day one every so often.
- Decision:
  - `scripts/reset-demo-data.sql`: one transaction that empties the seven tables people and the application write to (`RESTART IDENTITY`, so the first ticket is `HD-1001` again) and switches every category back on. Then restart the service, and the existing seeders fill it again.
  - No endpoint, no flag, no scheduled job, and nothing in the application knows about it.
  - It never touches `flyway_schema_history`, so no migration can run twice, and it changes no table, column or index: afterwards the database is a migrated database with nothing in it.
  - `DemoResetScriptTest` runs the file against a real database inside a transaction it rolls back, and also checks that the file warns about what it destroys before the line that destroys it.
- Why:
  - It deletes every account, ticket and comment, mine included. The safest reset is one a visitor cannot reach at all, and "you must be able to sign in to the database" is a much stronger gate than any role check I could write. An admin-only endpoint would be one stolen admin password away from wiping the demo.
  - It costs me two clicks a few times a year. That is the right price for something this destructive, and it needs no code, no migration and no new failure mode.
  - Categories are the one thing the reseeding depends on and an admin can break: the demo tickets name their category, and a category that was switched off cannot be used. Switching them all back on is enough, and is two lines rather than a copy of what the migrations insert.
  - A category an admin *added* during the demo is left alone on purpose. Removing it would mean the script carrying its own list of "the categories the migrations create" — a list that would quietly go out of date the first time a migration adds one.
- Trade-offs / alternatives:
  - It is manual. On a free plan there is no shell on the service and no scheduled job, so an automatic reset would need an endpoint or a job inside the application, which is the thing I decided against.
  - It leaves the response-time policies as an admin left them. New demo tickets are then measured against those minutes, which is odd but not broken, and nobody is going to notice on a demo.
  - An admin-only endpoint (`POST /api/v1/admin/demo/reset`, only in the `demo` profile, asking for a confirmation phrase) is the obvious next step if this ever gets tedious. It is written down for the hardening task rather than built now: it is a destructive endpoint, and a destructive endpoint deserves its own task with its own review.
  - Dropping and recreating the whole database would also work and is worse: it loses the schema as well, so the next start has to migrate from nothing, and a mistyped database name is unrecoverable.

## D76: The proxy's header cannot be read on this platform, so the login limit does not work there (2026-12-14, task H-020b)

- **Superseded by D78 (2026-12-14, task H-021).** The address *can* be read: `CF-Connecting-IP`
  carries it, the CDN refuses a forged one at the edge, and the limit works on the deployment now.
  This entry is kept because the reasoning in it still holds and because it set the condition that
  finally settled it - read one real request from inside the deployment before changing anything.
  Two things in it are wrong and are marked below: the measurements that read `/v3/api-docs` back
  (springdoc derives that URL itself, so they measured springdoc and not the request), and the
  conclusion that writing out the strategy is half of any fix.
- Context: the login rate limit counts failed attempts per client address and email, and takes that
  address from `getRemoteAddr()`. When I first wrote this decision the service was not deployed yet,
  so it said to change nothing and settle it with the live site in front of me. It is deployed now,
  and the live site did not confirm the plan - it refused it.
- **The rate limit does not work on the deployment.** Twenty failed logins for one email, from one
  client, one straight after another, returned twenty `401`s and not one `429`. The limiter is the
  first thing `AuthService.login` does, before the email is even looked up; it is keyed on
  `(address, email)`; and `AuthApiTest.sixthFailedLoginWithinAMinuteIsRateLimited` proves the sixth
  attempt is refused when the address holds still. So the address is not holding still: the
  platform's proxy reaches the container from more than one address, and every attempt opens a
  counting window of its own. That is worse than the problem this decision was written about - I had
  expected one allowance shared by every visitor, which is merely annoying - and it means nothing is
  slowing password guessing down on the live site today.
- What the platform does with each forwarded header, measured by sending one and reading the
  `servers` entry of `/v3/api-docs` back. **The instrument is not sound** (D78): that URL is
  springdoc's reading of the request and not the server's, which shows up in its echoing an
  `X-Forwarded-Host` in a configuration where Boot gives the valve no host header to apply. What
  came back therefore describes springdoc's view, not what the application received. D78 read the
  request object directly instead; where the two disagree, D78 is the one to believe. Why the live
  run here went to `http://` when a local one in the same state does not is **not explained** - I
  have no mechanism that fits both, and did not go looking once the request itself could be read.
  - It **replaces** `X-Forwarded-Proto`: a request sent with `X-Forwarded-Proto: http` still came
    back as `https://`.
  - It **passes `X-Forwarded-Host` and `X-Forwarded-Port` through** from the client untouched: a
    request with `X-Forwarded-Host: forged.example` came back as `https://forged.example`. An RFC
    7239 `Forwarded` header had no effect at all, so either the platform drops it or the library
    ignores it; either way nothing downstream acts on it.
  - `/v3/api-docs` already said `https://` before any of this was configured. I put that down to
    springdoc reading the forwarded headers itself rather than relying on the server, and used it to
    argue that the check never tested this setting. **That was wrong**, and the `none` experiment
    below disproved it: switching the server's support off turned the same entry into `http://` and
    stopped a forged `X-Forwarded-Host` being echoed. If springdoc were reading the headers itself,
    neither would have changed. Something in the server was doing it all along. What remains true is
    the conclusion that mattered - a dead rate limit passed a smoke test whose only proxy-related
    check was this one - but the reason is the opposite of what I wrote: the check does depend on the
    setting, and it is the scheme it tests, not the address.
- **`web-server` was deployed and measured, and it changes nothing.** Three bursts of six failed
  logins against the running service with the strategy live, each burst on an address no account
  uses:

  | burst | what it sent | result |
  |---|---|---|
  | no header | six logins, no `X-Forwarded-For` | six `401`s |
  | varying forgery | a different `X-Forwarded-For` each time | six `401`s |
  | fixed forgery | the same `X-Forwarded-For` six times | six `401`s |

  I read the third burst as proof that the valve never ran: had it been running it would have read
  that header, all six attempts would have shared a bucket, and the sixth would have been refused.
  `RemoteIpValve` only rewrites the address when the **immediate peer** matches
  `server.tomcat.remoteip.internal-proxies`, whose default is the private ranges (`10.0.0.0/8`,
  `192.168.0.0/16`, `169.254.0.0/16`, `100.64.0.0/10`, `fc00::/7`, `172.16.0.0/12`, `::1/128`,
  `127.0.0.0/8`, `fe80::/10` - read out of the `spring-boot-tomcat-4.2.0` jar's own metadata), so I
  concluded the peer is outside all of them.

  **That conclusion does not fit the evidence, and the contradiction is this:** the valve rewrites
  *nothing* when the peer is untrusted - the scheme included - yet with forwarded-header support on,
  `/v3/api-docs` reported `https://`, and switching it off turned that into `http://`. Something was
  rewriting the scheme, and `web-server` installs only the valve. So the valve was running.

  **Leading hypothesis, fitting all four observations.** The immediate peer *is* a trusted private
  address, so the valve runs and rewrites the scheme from `X-Forwarded-Proto`. It then walks
  `X-Forwarded-For` from the right, skipping internal entries, and lands on a **public, varying
  platform address** - the responses carry `Server: cloudflare` and `CF-RAY`, and the platform
  answers from a pool. The resolved address therefore changes per request, which is why no burst ever
  reached a limit; and a client's forged entries sit further *left* than that address, so they are
  never reached, which is why the fixed-forgery burst behaved exactly like the varying one rather
  than sharing a bucket. Nothing here is implemented or assumed settled - it is the hypothesis the
  measurement below has to confirm or kill.
- **Then setting `none` explicitly broke the demo, and that is how the rest of this was learned.**
  I shipped `strategy: none` believing it was Spring Boot's own default written out for the next
  reader. It is not. `ForwardedHeaderStrategy.get` takes the new property, else the deprecated
  `server.forward-headers-strategy`, and `adaptDeprecated(null)` returns `null` - so **absent is a
  third state**, and Boot decides what to do with it. On this platform that decision turns
  forwarded-header support on. Writing `none` switched off something that had been running since the
  first deploy. What it cost, measured on the live service:
  - `/v3/api-docs` `servers` went from `https://...` to `http://...`, because nothing was reading
    `X-Forwarded-Proto` any more, and a forged `X-Forwarded-Host` stopped being echoed back.
  - Swagger UI is served over `https`, so its "Try it out" began firing cross-scheme requests that
    the browser refuses. Confirmed in a browser rather than reasoned about: from the Swagger UI page,
    `fetch("http://<host>/actuator/health")` failed with `TypeError: Failed to fetch`. That is the
    single thing the README asks a visitor to click, so the demo's main action was dead for the
    twenty minutes between the two deploys.
  - And the login rate limit **started working**: with no valve, `getRemoteAddr()` becomes the
    proxy's own address, which holds still. Eight bursts of six failed logins each gave five `401`s
    and then a `429`, with and without a forged header. That is the shared allowance this decision
    originally expected - one bucket for every visitor - and it is the first configuration tonight in
    which the limit did anything at all.
- So the two effects pull against each other on this platform: the setting that lets the limit see a
  steady address is the same one that stops anything correcting the scheme. The demo needs the scheme
  more than it needs an allowance that one visitor can use up for everybody, so:
- Decision: **leave `server.request.header.forwarded.strategy` out of `application-prod.yml`
  altogether**, which is what the service shipped with and what Swagger UI needs, with a comment in
  the file saying why `none` is not the same as leaving it out. The login rate limit therefore does
  nothing on this platform, and that is written down rather than papered over.
- `framework` is not a way out of the trade-off. In Spring 7 `ForwardedHeaderFilter`'s wrapper
  overrides `getRemoteAddr` and `getRemoteHost` as well as `getScheme` - read off
  `spring-web-7.0.11` - and the filter has no trusted-peer concept at all, so the rate-limit bucket
  would become whatever a client writes in the header.
- What H-021 should weigh. **First the measurement, because it decides which of these is even on the
  table:** log one real request's `X-Forwarded-For` and `getRemoteAddr()` from inside the deployment.
  Everything below is a guess until that exists.
  - **If the hypothesis above holds** - the valve runs and merely resolves to the wrong entry - then
    the fix is to make it skip that entry, by widening `internal-proxies` to cover the platform's own
    address range so the walk continues past it, or to read `CF-Connecting-IP` instead via
    `server.tomcat.remoteip.remote-ip-header`. **Neither requires trusting an arbitrary peer**, which
    is what made the earlier options unpalatable, and both would give a correct scheme *and* a bucket
    per client. This is the better outcome and the one to aim at.
  - `none` **plus an explicit OpenAPI server URL** pins the scheme in configuration and gives a stable
    address, so Swagger UI works and the limit bites. But the address it stabilises on is the proxy's,
    which means **one allowance shared by the entire internet**: five wrong guesses from anybody lock
    out everybody for the rest of the minute. On a public demo that is arguably worse than no limit,
    and it is strictly worse than the option above. Keep it as the fallback, not the plan.
  - A **per-account** limit does not care about the address at all, and is the answer if the header
    turns out to be unreadable - at the cost D14 named, that somebody can lock another person out of
    their own account.
  - Whatever is chosen, the three bursts in part D of `docs/DEPLOYMENT.md` are the acceptance test,
    and the fixed-forgery one is the one that distinguishes a fix from a hole: it must stay at six
    `401`s under an address-based limit that works, because a client's own entry must never be the
    one that decides.
- What is NOT established, and matters:
  - What the platform actually puts in `X-Forwarded-For`. Nothing the application serves reports a
    header it received, so its contents have never been observed. Under the hypothesis above the
    header is present and its rightmost public entry is the platform's own varying address, but that
    is inference from the rate-limit behaviour, not a reading.
  - The platform documents none of this. Its docs do not mention `X-Forwarded-For`,
    `CF-Connecting-IP`, `True-Client-IP`, any recommended header for the client address, or the range
    its proxy connects from; the only related sentence is that its load balancer terminates SSL and
    forwards over HTTP. One documented detail points the same way as the measurement: the platform
    sets Gunicorn's `FORWARDED_ALLOW_IPS` to `*` for Python services, where Gunicorn's own default is
    `127.0.0.1`. That override is only needed when the peer is not a predictable address.
  - Its responses carry `Server: cloudflare` and `CF-RAY`, so there is a CDN in front, which may mean
    `CF-Connecting-IP` is present and is the header to read. Unverified.
- Why not fix it now:
  - Making the valve fire means widening `internal-proxies`, which tells Tomcat to believe
    `X-Forwarded-For` from **any** peer. That is safe only if nothing except the platform's edge can
    open a connection to this container, and that is not established. Believing a forged header is
    worse than reading the wrong address: it would let anyone pick their own allowance, or push
    somebody else into a locked one.
  - `framework` is worse again: `ForwardedHeaderFilter` has no peer check at all and reads the
    **first** entry, which is exactly what the client sent.
  - So the fix is a task with evidence behind it - find out what actually arrives, by logging the
    headers of one request on the deployment and reading it back - and not a line of configuration
    added on a hunch. Carried to H-021.
  - `server.forward-headers-strategy` is deprecated in favour of
    `server.request.header.forwarded.strategy`; both names and the replacement are in the
    `spring-boot-web-server-4.2.0` jar's metadata, which is where I checked rather than trusting the
    older spelling.
- How it is tested: `ForwardedHeadersTest` starts a real Tomcat, because the valve is part of the
  server and MockMvc does not run it, and reads the resolved address back **through the rate limiter
  itself** - the only thing the API exposes it through. Three tests run with `web-server` set and the
  peer on loopback, which Tomcat trusts, so the valve does run: an entry the client forged in front
  of the proxy's is ignored, a private hop appended behind the client's address is skipped, and two
  visitors behind the proxy get separate allowances. They are kept deliberately even though the
  deployment uses `none`: they are the control that makes the live result a statement about the
  platform rather than a guess, because they show the mechanism works when the peer is trusted. What
  failed on the deployment is the trust check, not the reading of the header. A fourth test pins that
  the production profile asks for `none`.
- Trade-offs / alternatives:
  - **The login rate limit protects nothing on the live site, and that is the honest state.** It
    works locally and in the tests, and it will work the moment the address can be resolved. In the
    meantime BCrypt's own cost is the only thing making guessing slow, and the unknown-email path
    pays that same cost so attempts cannot be told apart by timing. `docs/DEPLOYMENT.md` lists this
    under known limits rather than leaving a reader to assume the limit is live.
  - A per-account limit instead of per-address would work regardless of the address, and was
    rejected in D14 because it lets an attacker lock somebody out of their own account. That
    trade-off is unchanged, but it is now the obvious alternative if the header turns out to be
    unreadable, so H-021 should weigh it rather than only chasing the header.
  - Keeping the three bursts in part D of `docs/DEPLOYMENT.md` is a check in reverse: six `401`s is
    the expected result, and a `429` would mean the platform changed underneath this decision and it
    should be revisited.
  - `X-Forwarded-Host` stays spoofable, so `/v3/api-docs` will keep echoing a forged host back to
    whoever forged it. It is cosmetic: it only changes that caller's own response, nothing derives a
    link from it, and emails use `APP_BASE_URL`. With `none` the forged host does not reach the
    request object at all, only springdoc's view of it.
  - `server.tomcat.servlet.redirect-context-root` is deliberately left alone. Spring Boot's own note
    only calls for it when relative redirects are switched off, and this application serves from
    context path `/`, so there is no context-root redirect for a wrong scheme to appear on.
  - The limit is still per instance and in memory (D14), so a second instance would double it. That
    is written down in `docs/ARCHITECTURE.md` and is a problem for the day there is a second one.

## D77: The demo accounts' passwords cannot be changed at all (2026-12-14, task H-021)

- Context: the demo customer's and agent's passwords are printed in the README next to the live
  address, which is what lets a visitor look around without signing up (D64). `POST
  /api/v1/auth/change-password` is open to every signed-in user, so until now any visitor could sign
  in with a published password and change it. The account belongs to nobody, so there was nobody to
  put it right: the next visitor would be locked out until somebody ran the demo reset by hand. The
  README used to carry a warning about exactly that, which is an apology where a rule belongs.
- Decision: **the accounts the demo seeder creates cannot change their password.** The attempt is
  refused with `403 FORBIDDEN` and a message that says why and what to do instead - sign up for an
  account of your own. The refusal comes before the rate limiter and before any BCrypt work, because
  the answer does not depend on the passwords sent and reveals nothing a reader of the README does
  not already know.
- How it knows which accounts those are: a `SharedAccounts` interface in the `user` package with one
  method, `isShared(normalizedEmail)`. The `demo` profile supplies `DemoAccounts`, which reads the
  addresses out of the same `demo/people.yml` the seeder reads, so the two cannot drift apart - an
  account is shared because it appears in the demo, with no second list to keep in step. Every other
  profile gets `noSharedAccounts`, which answers no.
- Why not a column on `users`: it would put a demo-only idea into the schema of every installation
  and need a migration for it. The two profile conditions are opposites (`@Profile("demo")` and
  `@Profile("!demo")`), so exactly one bean exists and nothing depends on the order beans are found
  in; a missing bean would be a startup failure, not a quiet "nothing is shared".
- Why not match the email domain instead: `@northbridge.example` is content, not a rule. Reading the
  seeder's own file says what is actually true.
- What this does **not** cover, on purpose: a visitor can still write nonsense into tickets and
  comments, which the demo reset fixes and which costs nobody their way in. Nothing else can take an
  account away either - there is no endpoint that sets somebody else's password (an admin can change
  a name, a role and the active flag, and that is all), and deactivating an account is admin-only
  while the demo admin's password is not published.
- How it is tested: `SharedDemoAccountsTest` runs against the real seeded demo database, in the same
  context `DemoDataSeederTest` already starts. The seeded customer and agent are refused; the old
  password still works afterwards, which is the assertion that matters, because a refusal that
  changed the password anyway would be worthless; and an account registered during the test can
  change its password, so the way out the message points at is known to work. Taking the rule out
  fails three of the five - checked, not assumed.
- Trade-offs / alternatives:
  - The demo admin is seeded too, so its password is fixed as well. One rule for everything the demo
    creates is easier to hold in your head than "the published ones only", and `DEMO_ADMIN_PASSWORD`
    is set per deployment anyway.
  - A visitor who wants to try changing a password has to register first. That is one more step for
    a feature that is worth trying, and the message says so.
  - After a demo reset the accounts come back with the passwords from the environment, so rotating
    one still means changing it on the service *and* in the README (D64). That has not changed.

## D78: The visitor's address comes from `CF-Connecting-IP`, and only loopback is ever trusted (2026-12-14, task H-021)

- Context: D76 left the login rate limit not working on the deployment and said plainly that
  everything about the fix was a guess until one real request's headers had been read from inside it.
  That reading now exists. A temporary, agent-only endpoint returned what the application receives,
  and it settles the question - including two of my own earlier conclusions.
- **What actually arrives.** One request, nothing forged:

  | What | Value |
  |---|---|
  | `getRemoteAddr()` | `172.69.94.19` - a CDN address, not a private one |
  | `getLocalAddr()` | `::1` - the connection arrived on loopback |
  | `getScheme()` / `isSecure()` | `https` / `true` |
  | `X-Forwarded-For` | one entry, the real client address |
  | `X-Forwarded-Proto` | `https` |
  | `CF-Connecting-IP`, `True-Client-IP` | the real client address |
  | also present | `CF-IPCountry`, `CF-RAY`, `CF-Visitor`, `cdn-loop`, `render-proxy-ttl`, `rndr-id`, `X-Request-Start` |
  | not present | `X-Forwarded-Host`, `X-Forwarded-Port`, `Forwarded`, `Via` |

- **The resolved address does not hold still.** Six requests from one client, seconds apart, resolved
  to `162.158.162.113` five times and `172.71.198.70` once; later batches gave `172.70.219.81` and
  `172.69.94.19`. All four are in the CDN's ranges. So the address the limiter counts on is the CDN's
  edge, out of a pool - mostly the same one, sometimes not. That is why some earlier bursts of six
  reached a `429` and others did not, which had looked like two contradictory measurements and was
  really one flaky one.
- **The valve is running, and it eats the header.** Sending `X-Forwarded-For: 203.0.113.99` myself,
  the application then sees `X-Forwarded-For: 203.0.113.99,103.85.10.75` and
  `getRemoteAddr() = 162.158.162.113`. The platform's own entry is *gone from the header* and has
  *become the remote address*. That is precisely what `RemoteIpValve` does: walk the header right to
  left, stop at the first entry that is not an internal proxy, make it the remote address, and
  rewrite the header to what it did not consume. So the immediate peer is trusted - it is loopback,
  which Tomcat's default `internal-proxies` covers along with eight other ranges, and which
  `getLocalAddr() = ::1` says independently.
- This confirms D76's leading hypothesis and **kills the alternative I had been entertaining**, that
  `ForwardedHeaderFilter` was installed instead: the filter reads the *leftmost* entry, so
  `getRemoteAddr()` would have come back as my forged `203.0.113.99`. It did not.
- **The CDN's own header cannot be forged.** Tested one header at a time:

  | Forged | Result |
  |---|---|
  | `True-Client-IP` | reaches the application, **overwritten** with the real client address |
  | `CF-IPCountry` | reaches the application, **overwritten** |
  | `CF-Connecting-IP` | **refused at the edge**, `403` with the body `error code: 1000`. It never reaches the application at all |

- Decision: **read the client address from `CF-Connecting-IP`**, with
  `server.tomcat.remoteip.remote-ip-header: CF-Connecting-IP` in the prod profile.
  - `internal-proxies` is **narrowed**, to `127.0.0.1/32, ::1/128`, and that is half the decision
    rather than tidying. Tomcat's default trusts nine ranges - `10.0.0.0/8`, `192.168.0.0/16`,
    `169.254.0.0/16`, `100.64.0.0/10`, `fc00::/7`, `172.16.0.0/12`, `::1/128`, `127.0.0.0/8`,
    `fe80::/10` - and a peer inside any of them is trusted to speak for the client, after which the
    valve takes `CF-Connecting-IP` verbatim with no validation of any kind. This profile is what
    the published image runs (`backend/Dockerfile`) and what `docker compose --profile full up`
    runs, where there is no CDN in front and the peer is a Docker bridge address inside
    `172.16.0.0/12`. At the default, this decision would have handed every self-hosted deployment
    the exact bug it fixes for the hosted one: a different `CF-Connecting-IP` per attempt evades
    the limit completely, and somebody else's address spends their allowance. Loopback is what the
    measurement supports - `getLocalAddr()` came back `::1` - and nothing more.
  - `X-Forwarded-For` stops being read, so a visitor's own entry in it stops mattering altogether.
  - The scheme keeps working, because the valve goes on reading `X-Forwarded-Proto` - that is the
    thing H-020d broke, so a test pins it instead of a hope.
- **Which setting does the work, and a correction to D76 while I am at it.** D76 said absent is a
  third state, which is true, and I had concluded from it that writing `web-server` is half the fix.
  It is not: `server.tomcat.remoteip.remote-ip-header` switches the valve on by itself.
  `TomcatWebServerFactoryCustomizer.asRemoteIp` (read in the bytecode of `spring-boot-tomcat` 4.2.0)
  starts from `Usage.FOR_FORWARDED_REQUEST_HEADERS` and moves to `Usage.ALWAYS` the moment
  `protocol-header` or `remote-ip-header` has text, and `ALWAYS` means installed whatever the
  strategy says. I tried it: with the header set, `strategy=none` behaves the same as
  `strategy=web-server` for everything this change is about. The strategy is written out anyway, and
  it is not decoration: `TomcatWebServerFactory.addRemoteIpValveIfNecessary` hands the valve
  `X-Forwarded-Host` and `X-Forwarded-Port` *only* when the strategy asked for it, so without it the
  valve rewrites the address and the scheme but not the host. It also keeps the valve there for the
  day somebody removes the header line - reading the default `X-Forwarded-For` - instead of going
  back to being deduced from `CloudPlatform.getActive(environment)`. The scheme itself comes from
  Tomcat's own default `protocolHeader`, `X-Forwarded-Proto` (read in `tomcat-embed-core` 11.0.27),
  which is why it keeps working either way.
- **What pins it, and what cannot.** `ForwardedHeadersTest` boots a real server on a random port and
  checks that two addresses in `CF-Connecting-IP` get an allowance each (this fails if the header
  setting is removed - verified by removing it), that an `X-Forwarded-For` the client writes decides
  nothing, and that the application still reads a forwarded request as secure. That last one is
  measured through `Strict-Transport-Security`, which Spring Security writes only on a secure
  request, with a companion test that sends no header and requires the header to be absent. Reading
  `/v3/api-docs` back was the obvious check and is not a sound instrument: that URL is springdoc's
  own reading of the request rather than the server's. With `strategy=none`, where Boot gives the
  valve no host header at all, the document still came back carrying the `X-Forwarded-Host` of the
  request - so it reports something above the request object and cannot say what the application
  received.
- **"Trust any peer" was the other option and is still refused.** Widening `internal-proxies` to
  cover the CDN's ranges would make the valve walk past the edge address to the client's own entry,
  and would also work. What would have to be true first is that *nothing except that CDN can open a
  connection to this container* - because the moment something can, it writes its own
  `X-Forwarded-For` and picks its own allowance, or pushes somebody else into a used-up one. Nothing
  establishes that: the platform documents neither the address its proxy connects from nor whether
  the container is reachable any other way. `CF-Connecting-IP` needs none of it, which is why it wins
  even though both would fix the symptom.
- **What this nearly shipped, recorded because the measurement did not protect me from it.** I read
  Tomcat's nine-range default out of the bytecode myself, and then wrote "the only peer ever trusted
  stays loopback" into five files, including two that a reader is meant to trust. The reasoning that
  refused the CDN-ranges option - that it needs a premise nothing establishes - applied word for word
  to what I had actually configured, with nine ranges instead of one. A review of the diff caught it.
  `ForwardedHeadersFromAnUntrustedPeerTest` now reproduces it: with loopback inside the trusted set,
  six attempts under six forged addresses get six allowances and the test fails with `401` where it
  requires `429`.
- Why not a per-account limit (D14's alternative): it is not needed any more. It was the answer if
  the address turned out to be unreadable, and it is readable. It also carries the cost D14 named,
  that somebody can lock another person out of their own account.
- Why not `none` plus a pinned OpenAPI server URL (D76's fallback): it stabilises on the proxy's
  address, which is one allowance shared by the entire internet - five wrong guesses from anybody
  locks out everybody for the rest of the minute. Strictly worse, and now unnecessary.
- Two things the limit still does not do, neither of them new: the key is the exact address string,
  so an IPv6 visitor - who controls at least a `/64` - can rotate the low bits for a fresh allowance
  each time, which keying the `/64` would close; and the address logged at WARN for a blocked window
  (D14) used to be the CDN's edge and is now an identifiable visitor, which is a change in what that
  line means even though the line did not change.
- What this costs: the application is tied to this CDN's header. Moving to a platform without it
  leaves `remote-ip-header` naming a header nobody sends. For a client that sends nothing the
  address falls back to the peer, which is where this started; for a client that sends the header
  itself, the answer depends entirely on `internal-proxies` still being loopback-only, which is why
  that line is now written out and asserted. No test can go red for a platform move, since the tests
  synthesise the header themselves and the profile test reads the file - what goes red is removing a
  line from the file. Step 10 of the deployment smoke test is what catches the platform.

## D79: A content security policy that Swagger UI can live with (2026-12-14, task H-021)

- Context: the hosted demo answered with `X-Content-Type-Options`, `X-Frame-Options` and HSTS, which
  are Spring Security's own defaults, and with nothing else. Two headers were missing, and one of
  them - the content security policy - is the only one that constrains what a page this API serves
  is allowed to load. The API serves exactly one page, Swagger UI, and it is the one thing the
  README asks a visitor to click, so a policy that breaks it breaks the demo.
- Decision: one policy for every response, in `SecurityConfig`:
  `default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:;
  font-src 'self'; connect-src 'self'; object-src 'none'; base-uri 'self'; form-action 'self';
  frame-ancestors 'none'`, plus `Referrer-Policy: no-referrer`.
- `data:` in `img-src` is needed and is not the gratuitous relaxation it looks like: `swagger-ui.css`
  carries twenty `data:image/svg` URIs on controls the page really uses - `.checkbox`,
  `.copy-to-clipboard`, `.dialog-ux`, `.model-toggle`. Checked in the webjar after a review argued
  the opposite from the four `data:` PNGs, which do belong to `debug-grid` rules nothing applies.
  The favicons are ordinary files. `blob:` is deliberately absent: Swagger UI would want it to
  preview an image response body, and no endpoint here returns one.
- **`'unsafe-inline'` is in `style-src` and nowhere else, and it is the cautious choice rather than
  a proven requirement.** What is established: the page renders with it, checked in a browser. What
  is not: whether it renders without it. I first wrote that React's inline styles force the
  directive; a review pointed out that React applies them through the CSSOM, which CSP does not
  govern, and it is right - so the reason I gave was wrong even though the setting may still be
  needed. Swagger UI 5.35.1's `index.html` carries no inline `<style>` either. Worth revisiting with
  `Content-Security-Policy-Report-Only` and a browser console, which costs one deploy and would let
  the directive go. Scripts are the ones that matter for script injection and
  they stay `'self'`: I checked the webjar this build serves rather than assuming, and its
  `index.html` carries no inline `<script>` at all - the initialiser is a separate file - so nothing
  needed relaxing there. `'unsafe-eval'` is absent and a test asserts it stays absent.
- Why `no-referrer` rather than `same-origin` or `strict-origin-when-cross-origin`: this is an API,
  not a site with outbound links, so it has no use for telling anybody else which of its addresses a
  request came from. Sending nothing costs nothing here.
- Why `frame-ancestors 'none'` as well as the `X-Frame-Options: DENY` that Spring Security already
  sends: they are the same rule for different generations of browser, and keeping both costs a
  header.
- `X-Content-Type-Options` and `X-Frame-Options` are not configured here, because they are already
  defaults. `SecurityHeadersTest` asserts all four on real responses anyway, which makes the two
  default ones a guard against somebody switching the defaults off. Proved the tests can fail by
  taking the `headers(...)` block out: exactly the two configured headers went red and the two
  defaults stayed green, which is what the test's own javadoc says should happen.
- What this does not prove: that a browser renders Swagger UI under the policy. No test in this
  repository can, so that is checked in a real browser against the deployment and written into the
  progress notes rather than claimed here.

## D80: The actuator surface is pinned by what Actuator reports, not by the YAML (2026-12-14, task H-021)

- Context: `application.yml` has exposed `health, info` with `show-details: never` since H-002, and
  H-021 asked for a test that fails if somebody adds to that list.
- Decision: assert the **discovery page**, `GET /actuator`, rather than the property. It links every
  endpoint Actuator actually exposes over HTTP, so an addition shows up whichever way it arrived -
  `application.yml` or a dependency that brings its own endpoint. Asserting the property would only
  catch somebody editing that one line.
  - Its reach is one Spring context, the one the test profile builds. An endpoint exposed only by
    `application-prod.yml`, by the demo profile or by a `MANAGEMENT_*` variable in the hosting
    dashboard is invisible to it. No profile overrides `management.*` today, which is the only
    reason this currently reaches production too.
  - `containsOnlyKeys("self", "health", "health-path", "info")`: `health-path` is health's own
    templated `/actuator/health/{*path}` entry and `self` is the page doing the linking.
  - Proved it fails by adding `beans` to the list: the test went red and named `beans`.
- And what health tells an anonymous caller is now asserted as the **whole body**, not as the absence
  of the fields I thought to check. Reading the answer was worth it: it is
  `{"groups":["liveness","readiness"],"status":"UP"}` rather than just the status. Those two words
  are Spring Boot's availability probe groups and say nothing about the machine, so they are fine -
  but they were not what I expected, and the test now fails if anything else joins them.

## D81: One correlation id per request, in the logs, the response and the error body (2026-12-14, task H-021)

- Context: when somebody says "it failed a minute ago", the only way to find the log lines behind it
  was to guess from timestamps. Nothing tied a request's lines together, and nothing tied the answer
  the caller saw to the lines at all.
- Decision: a filter gives every request an id, kept in SLF4J's MDC under `correlationId`.
  - **Taken from `X-Correlation-Id` if the caller sent one**, so a client that already has an id for a
    piece of work keeps using it, and generated as a UUID if not.
  - **Returned on every response** in the same header, and **repeated in every `ProblemDetail`**,
    because the body is what gets pasted into a bug report.
  - **In every log line**, through `logging.pattern.correlation: "[%X{correlationId:-}] "`. Spring
    Boot's default console pattern already has a slot for this and leaves it empty, so no custom
    logback file is needed and no tracing dependency - the property works off any MDC key. Checked
    against real output rather than assumed.
  - **Carried into background work** by `MdcTaskDecorator` on the notification and mail executors, so
    the `@Async` listeners write lines with the id of the request that caused them.
- **An inbound id is checked before it is believed:** at most 64 characters of letters, digits,
  dashes and underscores, otherwise it is thrown away and a fresh one generated. The value goes into
  log lines and straight back out in a response header, so a caller who could put a newline in it
  could forge log entries or split the response headers. Refusing the value rather than the request
  costs the caller nothing but their own tracing.
- Two things that look like detail and are not:
  - **The filter runs at `HIGHEST_PRECEDENCE`**, before Spring Security's chain at `-100`. A request
    refused with `401` never reaches a controller, and it still has to be traceable.
  - **It also runs on the error dispatch**, which `OncePerRequestFilter` sits out by default, and it
    remembers its choice in a request attribute. The container dispatches a second time to render an
    error, after the first dispatch has cleared the MDC, so without running there the error page
    would be the one answer whose log lines carry no id. The attribute is what keeps the *response
    header* honest: the second run sets the header again, and without it a generated id would be
    minted afresh and overwrite the first, handing the caller an id that appears in none of the log
    lines of the request that was actually handled.
    - **Corrected after review.** The first version of this entry, and the commit message of
      `f801a86`, said instead that the *error body* would quote an id found in none of its log lines.
      That failure mode does not exist: the body of an error dispatch is written by Boot's
      `BasicErrorController` as a plain attribute map, with no `correlationId` and no `code` in it at
      all - which is a separate problem, and is being dealt with on its own. The mechanism is right and the reason
      given for it was wrong, which is the second time in this task that a confident claim needed
      checking against the code rather than being believed.
    - The test for this was also wrong and could not fail: `OncePerRequestFilter.skipDispatch` only
      consults `shouldNotFilterErrorDispatch()` when `jakarta.servlet.error.request_uri` is set, and
      the test set neither that attribute nor the dispatcher type, so it was an ordinary second
      request. Setting both makes it go red when the override is removed - checked.
- The decorator copies the MDC **when the task is submitted**, not when it runs. By the time a queued
  notification starts, the request that asked for it has finished and cleared its own MDC.
- Not done, and worth knowing:
  - The scheduled jobs (SLA breach, auto-close) get no id, because nothing requested them. If they
    ever need one, it is an id per run rather than per request.
  - The filter sits out `DispatcherType.ASYNC`, which is `OncePerRequestFilter`'s default. Nothing in
    the application streams a response today, so nothing is missing an id; if the assistant ever
    answers over SSE, that dispatch will log without one.
  - Browser JavaScript cannot read `X-Correlation-Id` across origins unless it is listed in the CORS
    exposed headers. There is no CORS configuration yet; when the frontend gets one, the header has
    to be named there.

## D82: The error path answers with a ProblemDetail, like everything else (2026-12-16, task H-021)

- Context: reviewing every error answer before the release turned up two that were not like the
  others, both found by sending real requests rather than by reading code.
- **`/error` answered `{"timestamp":"...","status":999,"error":"None"}`** as plain
  `application/json`. That is Spring Boot's own `BasicErrorController`: not a problem detail, no
  `code` for a client to branch on, no correlation id, and a status of 999, which is not a status.
  Almost nothing reaches that path - `GlobalExceptionHandler` turns practically every failure into a
  problem detail first - but the few that do are exactly the awkward ones: a `sendError` from a
  filter, or a failure raised before any controller was chosen.
  - Decision: `ErrorPathController` implements `ErrorController`, which is how Boot is told to stand
    down (its own controller is declared `@ConditionalOnMissingBean(ErrorController.class)`, checked
    in the bytecode rather than assumed). It answers with a problem detail carrying the real status,
    a `code` and the correlation id.
  - **The body is built from the status alone.** None of the error attributes the container offers -
    message, exception, stack trace - is read, so there is nothing to leak and nothing that a later
    configuration change could start leaking.
  - A request sent straight to `/error` has no status attribute and is answered `500`. The path is an
    internal forward target, so arriving there without a failure is already not a normal thing;
    whatever it answers, it should not be 999.
  - It is `@Hidden`, so it stays out of the OpenAPI document. Adding the controller put an
    `error-path-controller` tag into the published API description and turned the test that pins the
    tag order red, which is how I noticed: `/error` is somewhere the container forwards to, not
    somewhere a client calls, and documenting it would invite calls to it.
- **An unknown path under the API answered "No static resource api/v1/nope."** Spring reaches that
  case through its static-resource handling, and said so: it names machinery the caller has no
  business knowing about, and hands the path back to them. Now it says only "There is nothing at this
  path." (`handleNoResourceFoundException`).
- Checked and deliberately **not** changed: a `405` carries `code: BAD_REQUEST`. That reads oddly,
  but `ErrorCode.BAD_REQUEST` is documented as the catch-all for "any other client error that has no
  specific code, for example an unsupported HTTP method" - it is the intended answer, and changing it
  would break any client that already branches on it.
- Known limit, left alone: a request Tomcat rejects before the filter chain runs - a malformed
  percent-escape in the URL, say - is answered by the container itself with a small HTML page and
  none of this applies, including the correlation id and the security headers. Checked what that page
  actually says: `HTTP Status 400 - Bad Request` and nothing else, with no version, no class name and
  no stack trace, so it discloses nothing. Changing it would mean replacing Tomcat's error valve,
  which is not worth it for a malformed URL.

## D83: Dependencies checked against OSV, by a script that can prove itself (2026-12-16, task H-021)

- Context: the release needed a dependency check with a written result, and the repository has
  Dependabot *version updates* configured but **security alerts are switched off** - that is a
  setting in the repository, not a file, so it cannot be turned on from here.
- Decision: `scripts/check-dependencies.ps1` resolves the real runtime classpath with
  `dependency:list -DincludeScope=runtime` and asks osv.dev's `querybatch` API about every package.
  OSV aggregates the GitHub Advisory Database among others - the same data behind Dependabot alerts -
  and needs no account or key. Only `group:artifact:version` of public packages leaves the machine.
- **Result on 16 December 2026: 121 runtime dependencies, no known vulnerabilities at any severity**,
  so there is nothing to excuse or explain away.
- **The script can prove it still works.** `-SelfTest` plants log4j-core 2.14.1 and jackson-databind
  2.9.8 and fails unless both are reported. A clean answer from a check that has quietly stopped
  working is worse than no check, because it is believed. The self-test passed the same day, finding
  seven advisories on log4j-core alone.
- Why a script and not a Maven plugin: the OWASP dependency-check plugin needs an NVD API key and a
  long first download, and it is not one of the dependencies this project pins. This asks a public
  API and is about twenty lines of work.
- Not covered, deliberately: the pinned base images (nothing watches them for new CVEs yet, and
  Dependabot for Docker images is out of scope for this task) and the frontend and AI service, which
  need `npm audit` and a Python equivalent of their own.
- Not in CI yet. It is a command to run, not a gate: making it a gate means deciding what happens
  when a new advisory lands on a release day, and that decision has not been made.
## D84: A wait for a row lock has a limit, and a clear answer at the end of it (2026-12-16, task H-021)

- Context: PostgreSQL's `lock_timeout` default is `0`, which means wait for ever. Checked on the
  running database rather than assumed: `SHOW lock_timeout` answered `0`. This application takes real
  row locks - `select ... for update` on refresh tokens, categories and tickets - so a request that
  wanted a row another transaction was holding would simply stop.
- What that actually looked like, measured: with the lock held and no `lock_timeout`, the request sat
  there until the connection's `socketTimeout` killed it and then answered **500, "An unexpected
  error occurred."** In production `socketTimeout` is 300 seconds, so that is a five-minute wait
  ending in a generic server error - the caller cannot tell a locked row from a broken application.
- Decision: the connections set `options: -c lock_timeout=10000`, and
  `PessimisticLockingFailureException` (which `CannotAcquireLockException` extends, so both arrive
  there) is answered **409** with "Someone else is changing this right now. Please try again in a
  moment."
  - Ten seconds is far longer than any of these locks should be held and far shorter than five
    minutes. A row somebody else is mid-change is the same situation to a caller as a row somebody
    else has just changed, which already answers 409, so the two now agree.
  - `options` is a PostgreSQL JDBC connection property; Hikari's `data-source-properties` become the
    driver's `Properties`. Confirmed against the driver's own documentation, not from memory.
- **It applies to the migration connection too, and that is deliberate.** Flyway takes its own lock
  with `pg_try_advisory_lock`, which does not block, but a migration still takes table locks. One
  that cannot get them now fails quickly and visibly instead of holding up a deploy indefinitely.
- Proved both ways rather than asserted: with the row held, the request answers 409 in well under a
  second; with `lock_timeout` set back to `0` and the socket bounded at five seconds instead, the
  same request answers 500 after about six. The second test renames the same category with nobody
  holding it and succeeds, so the 409 is the lock and not the request.
- Not changed: `statement_timeout`. A slow query is a different problem from a blocked one, and
  `socketTimeout` already bounds it; picking a statement limit needs numbers from real traffic.

## D85: The AI service is a uv project with a src layout, and every version is locked (2026-12-17, task H-022)

- Context: the second application in the repository, in a different language. It has to be installable
  the same way on my machine, in CI and in an image, and it has to be obvious from the outside which
  versions it actually runs.
- Decision:
  - **uv**, with `uv.lock` committed. `pyproject.toml` declares a lower bound for each dependency and
    the lock file pins the exact version. CI and the image both install with `uv sync --locked`, which
    fails rather than quietly resolving something newer.
  - **Python 3.12**, written in `ai-service/.python-version`. uv fetches that version itself, so
    Python does not have to be installed separately.
  - A **src layout**: the code is in `ai-service/src/app/`, and the tests import `app` the way a
    deployment does - out of the installed package - rather than because it happens to sit next to
    them. The image installs it with `--no-editable`, so the final image carries a real package and
    no link back to a source tree it does not contain.
  - Runtime dependencies and development ones are separate groups. `uv sync --no-dev` in the image
    leaves ruff, pytest and the FastAPI CLI out of every deployment.
- Why a lower bound in `pyproject.toml` and the exact version in the lock, rather than `==` in both:
  the lock is what gets installed, everywhere; writing the same number twice means two places to
  change and a way for them to disagree. The lower bounds are the real claim - "this code needs at
  least this" - and they are set to versions that exist, by pinning them to whatever uv resolved.
- Dependencies beyond the ones first chosen for this service, and why each is here:
  - `testcontainers[postgres]`, so the tests that need a database start the same pgvector image the
    backend's integration tests use. The alternative was a hand-written `docker run` wrapper, which is
    the same thing with more code and fewer eyes on it. Development group only.
  - `httpx2`, because Starlette's test client now warns that `httpx` is deprecated for it. Development
    group only. The service's own HTTP client comes with the task that first needs to call something.
  - `uvicorn[standard]`, which is the server FastAPI runs on and which had not been named.
- Trade-offs:
  - A src layout means the package has to be installed before the tests can run, so `uv sync` is a
    real step and not a convenience. In exchange, a test can never pass because of a file that would
    not be in the image.
  - The lock file is a merge conflict waiting to happen on a busy project. On this one it is one
    person, and `uv lock` regenerates it.

## D86: A missing setting stops the AI service too, and no value is ever printed (2026-12-17, task H-022)

- Context: D70 settled this for the backend. The same reasoning applies to a second service in a
  container, where nobody is watching the log either.
- Decision:
  - `DATABASE_URL`, `INTERNAL_TOKEN` and `BACKEND_URL` have no default. Missing, empty or blank, and
    the service stops with one message naming every one of them at once and what each is for.
    `LOG_LEVEL` defaults to `INFO` and is accepted in any case.
  - The check runs where a real start runs it: importing `app.main` is what uvicorn and the FastAPI
    CLI do, and that import is where the settings are read. The message goes to standard error and the
    process exits 1, instead of a stack trace of frames from inside a settings library.
  - **No value ever appears in the message.** Pydantic's own error text repeats the value it rejected,
    so the new error is raised `from None` and built only from the variable names. The shared secret
    is held as a secret value, so printing the settings object, or a traceback that carries it, shows
    asterisks.
  - An empty variable counts as not set, exactly as the backend treats a blank setting.
  - Settings come from the environment first, then from `ai-service/.env` and the repository's `.env`.
    Variables that file holds for the backend are ignored rather than refused.
- Why: naming all of them at once means one restart instead of three, and on a hosting platform each
  restart is minutes. A rejected value may be a mistyped secret, and the log is read by other people -
  so the message says which variable, never what was in it.
- Proved rather than asserted: the tests start the real thing in a separate process, in an empty
  directory so that no `.env` can supply what the test took away, and read what it printed. There is a
  test for every variable on its own, a mirror test that a complete environment starts cleanly - without
  it the first ones would also pass if importing the application were broken for another reason - and
  one that an unusable `LOG_LEVEL` is named without its value being echoed. The same thing was checked
  on the built image: `docker run` with no environment exits 1 and prints the three lines.
- Trade-offs:
  - Reading `.env` is a convenience for a laptop and a surprise waiting to happen in a test, which is
    why every test that checks the settings switches the file off explicitly.
  - `BACKEND_URL` is required although the service does not call the backend yet. A default of
    `localhost` would be wrong everywhere but a laptop, which is the start most in need of the check.

## D87: `/health` is public, says 503 when the database is away, and the container reads its body (2026-12-17, task H-022)

- Context: Docker and the hosting platform both need to ask "is this instance working?", and neither
  has a token. D69 settled the same question for the backend.
- Decision:
  - `GET /health` needs no token and answers `{"status":"up","db":true}`, or **503** with
    `{"status":"down","db":false}` while the database does not answer. A caller that reads only the
    status code therefore still sees the trouble, and the body says which part is at fault.
  - The health probe waits five seconds for a connection, not the thirty a request waits. A platform
    gets a useful "cannot reach the database" instead of a long silence.
  - The container's `HEALTHCHECK` reads the body and requires `"status":"up"`, over `127.0.0.1`, on
    the port the service was told to serve.
  - That check is a module in the image (`app/healthcheck.py`), run as `python -m app.healthcheck`,
    not a line of Python inside the Dockerfile.
- Why:
  - There is nothing in the answer worth protecting: a status and a boolean. A token in a health check
    would be a secret in an image, which is worse than a public status.
  - Checking the body matters because a reverse proxy or a half-started server can answer 200 with
    something else entirely.
  - Python makes the request itself. Neither curl nor wget is in the `python:slim` image, and
    installing one would add a package, and its CVEs, to every deployment in order to make one HTTP
    call Python can already make.
  - A module rather than a one-liner for two reasons: a failing check prints a sentence a dashboard can
    show instead of a stack trace, and it can be tested. A health check that cannot fail is an outage
    nobody is told about, so there are tests for "up", for 503, for a 200 that does not say up, for an
    answer that is not JSON, and for nothing listening at all - each against a real HTTP server on the
    loopback address.
  - Five seconds is generous, not tight: on the backend's own deployment the first query after eight
    idle minutes answered in 0.33 s (D73).
- Measured on the built image: with PostgreSQL stopped, `/health` answers 503 within a second, the
  container turns unhealthy after three failed checks, and `docker inspect` shows
  `answered 503: {"status":"down","db":false}` rather than a traceback. Starting PostgreSQL again
  brings it back to healthy **with no restart at all** (`RestartCount` stayed 0), because the pool
  holds nothing while idle and the next check opens a fresh connection.
- Trade-offs:
  - A platform that restarts an unhealthy instance will restart this one when its database is away,
    which fixes nothing. The alternative - reporting the service as up while it cannot do its work -
    hides the fault instead, and the backend already made the same choice.
  - `/health` is meant to name the LLM provider as well. There is no provider yet, so the field
    arrives together with them, in the next task.

## D88: Only the backend may call the AI service, with one secret compared in constant time (2026-12-17, task H-022)

- Context: the AI service has no user accounts. It is called by the backend, and in the next tasks it
  will act for a customer using that customer's own token, which it only ever passes back to the
  backend.
- Decision:
  - Every route except `/health` requires the shared secret in an `X-Internal-Token` header. The
    guard is a dependency on the **router**, not on each route, so a route added later is protected by
    being added at all.
  - `hmac.compare_digest`, on the values encoded as **bytes**.
  - A refusal is `401` with `{"code": "UNAUTHORIZED", "detail": "A valid X-Internal-Token header is
    required."}` whether the header was missing or wrong. Which of the two it was goes to the log.
  - It is declared as a security scheme, so the OpenAPI description says how to call the service and
    Swagger UI offers a field for the token.
  - Every error this service answers with has the same shape, `{code, detail}`, including the
    framework's own 404 and 405. The backend's clients already read a `code`, and two formats from one
    API is a trap. The handler is registered for Starlette's own exception class and not FastAPI's
    subclass of it, because the framework raises the base one - registering the subclass catches only
    what this service raises itself, and a 404 would come back in a shape nothing else uses.
- Why constant time: a plain `==` stops at the first character that differs, so how long it takes says
  how much of a guess was right. That is enough to find a secret one character at a time. Comparing as
  bytes and not as text is not a detail either: `compare_digest` raises on anything outside ASCII, and
  header values are decoded as latin-1, so a header with an accent in it would have been a 500 instead
  of a refusal. There is a test that sends exactly that.
- How the guard is pinned: a test reads the service's **own OpenAPI document** and fails if anything
  but `/health` is described without a security requirement, plus the mirror - that `/health` is the
  only one that is. A route guarded in the code but described as open is still a lie to everyone
  reading the description, and the description is what Swagger UI and future clients go by.
- Trade-offs:
  - The API description itself stays readable without a token, so anyone who can reach the service can
    read the list of routes. The routes answer nothing, and the service is not meant to be reachable
    from outside the deployment in the first place.
  - One shared secret means rotating it is a restart of both services. For two services that is the
    right trade; anything else here would be a key management system for one key.
  - The 422 that a request body can produce is not shaped yet, because no route takes a body. It gets
    the same treatment in the task that adds the first one.

## D89: The AI service's pool holds nothing while idle, and teaches every connection the `vector` type (2026-12-17, task H-022)

- Context: the same hosted database as the backend, which suspends itself after a few minutes without
  a query and is billed by the hour it is awake. D73 settled the shape of the backend's pool for
  exactly these reasons.
- Decision: a psycopg 3 `AsyncConnectionPool` opened and closed by the application's lifespan, with
  `min_size` **0**, `max_size` 5, an idle connection closed after 60 s, no connection older than
  10 minutes, 30 s to get one from the pool, 20 s for the driver to open one, and **no keep-alive**.
  Each new connection is checked before it is handed out, and is registered with the `vector` type
  through pgvector's adapter.
- Why:
  - An idle connection to a database that has suspended itself is a dead connection. Holding none
    means there is nothing to go stale, and the cost is one fresh connection on the first request
    after a quiet spell - the same request that is waiting for the database to wake anyway.
  - A keep-alive ping is psycopg's and Hikari's usual answer and is exactly wrong here: it would keep
    the database awake, and billable, around the clock.
  - Opening the pool does not connect, so a database that is away does not stop the service from
    starting. It shows up in `/health` instead, which is where it belongs.
  - Checking a connection before handing it out costs one round trip per request and saves the request
    that would otherwise be given a connection the database closed while it sat in the pool. For a
    service this quiet that is the right way round.
- Why the `vector` type is registered on every connection, and what it costs: without it an embedding
  has to be written and read back as text on every query. The type comes from the extension the
  backend's **first migration** creates, so a database the backend has never started against cannot
  serve this service at all: registering fails, the connection is not handed out, and `/health`
  reports the database as down. That is the honest answer, since nothing could be stored there. It
  also means the service recovers by itself once the backend has run - it keeps no connection, so the
  next check opens a fresh one and finds the type. Measured: stopping and starting PostgreSQL under a
  running container goes unhealthy and back to healthy with `RestartCount` still 0.
- Trade-offs:
  - Five connections is a low ceiling, as it is for the backend. One small instance against a database
    that allows about a hundred is nowhere near it.
  - In compose the service waits for the database but **not** for the backend, although the type it
    needs comes from the backend's migration. Waiting would add minutes to every `up` for a case that
    happens once, on a database nobody has migrated yet, and that fixes itself.

## D90: `ci-ok` compares every job's result with what the path filter asked for (2026-12-17, task H-022)

- Context: `main` is protected by one required check, `ci-ok`, which until now passed when every job
  either succeeded **or was skipped**. Jobs are skipped by a path filter, and a filter is a list of
  paths somebody wrote by hand.
- The hole, which is not hypothetical: in H-020a the backend's tests were reading
  `scripts/reset-demo-data.sql` and `render.yaml` with neither path in the filter. A pull request
  touching only the reset script - the one place in this repository where a mistake wipes the demo -
  would have skipped the whole backend job, and `ci-ok` would have gone green on a run that tested
  nothing. It was caught in review, not by the check.
- Decision: `ci-ok` reads the `changes` job's outputs as well as every job's result, and a job whose
  filter said `true` has to have **succeeded**. Skipped is accepted only for a job the filter did not
  ask for. The `changes` job itself is checked separately, since a crash in it would leave every other
  answer empty and let everything through. Each run also prints what the filter decided, so a missing
  job is never a mystery.
- Why not simply require every job on every pull request: a docs-only change would then wait twenty
  minutes for a backend build that cannot be affected, which is how people learn to stop reading CI.
  The filter is worth having; it just has to be the thing that is checked, not the thing that is
  trusted.
- Checked by running the script with each combination rather than by reading it: both jobs skipped on
  a docs-only change passes; a job skipped while its filter said `true` fails; so do a failure, a
  cancellation and a crash in the filter job; and a job that ran although the filter said `false` is
  accepted, because running more than asked is not a fault.
- Trade-offs:
  - Adding a job now means two edits instead of one: `needs`, and a line in the list `ci-ok` checks.
    That is the cost of the check knowing what it is checking. Branch protection still never changes.
  - A hyphen inside a GitHub expression reads as subtraction, so the filter outputs use underscores
    and job ids are read with brackets. Ugly, and the alternative is an expression that silently
    evaluates to something else.

## D91: Psycopg's async mode cannot use the event loop Windows picks by default (2026-12-17, task H-022)

- Context: development happens on Windows; the deployment is Linux. Found the hard way - every
  database test failed with `PoolTimeout` after 30 seconds, and the log underneath said
  *Psycopg cannot use the 'ProactorEventLoop' to run in async mode*.
- What is actually true, read off uvicorn's own source rather than guessed
  (`uvicorn/loops/asyncio.py`): on Windows it returns `ProactorEventLoop` **unless** it is running
  with a subprocess, which is what `--reload` does, and then it returns `SelectorEventLoop`.
- Decision:
  - The tests ask pytest-asyncio for a selector loop on Windows, through the
    `pytest_asyncio_loop_factories` hook. (Overriding the `event_loop_policy` fixture is the older way
    and is deprecated in pytest-asyncio 1.5.)
  - Locally the service is run with `uv run fastapi dev`, which reloads and therefore gets a selector
    loop. `docs/DEVELOPMENT.md` says so, and says what happens without `--reload`: the service starts,
    serves, and reports the database as unreachable although it is right there.
  - Nothing is changed in the application itself. The loop is chosen by whatever starts it, before the
    application is imported, so the application cannot fix this from inside.
- Why not force a policy at import time: uvicorn hands `asyncio.run` a loop factory of its own, so a
  policy set while importing the application would be ignored - and a service quietly rewriting the
  event loop of whatever embeds it is worse than a documented command.
- Trade-offs:
  - A real `uvicorn` command on Windows without `--reload` is a trap, and the only protection is the
    note in the guide. It costs nothing on Linux, where the selector loop is the default, so the
    container and the deployment never meet it.
  - `pytest -W error` is on, which is what made the deprecated fixture visible instead of a warning
    nobody reads.

## D92: One protocol, three providers, and the tests run against the one that reaches nothing (2026-12-17, task H-023)

- Context: the AI features need a language model. Gemini's free tier is what the deployment can
  afford, a model on my own machine is what I want while writing a prompt, and the tests must need
  neither.
- Decision: `app/llm/base.py` defines `LLMProvider` as a `typing.Protocol` with three methods -
  `generate`, `generate_with_tools`, `embed` - and everything above it is written against that.
  `GeminiProvider` uses the official `google-genai` SDK, `OllamaProvider` Ollama's own HTTP API,
  and `FakeProvider` answers from a script. `LLM_PROVIDER` chooses one.
- Why a protocol and not a base class: a class is a provider because it has the methods, not
  because of what it inherits. So the fake provider imports no SDK, and a test run has no way to
  reach the network even by accident.
- What the fake provider is for, beyond "a stand-in": it records what it was asked. The half worth
  testing about a feature that calls a model is the prompt it built and the tools it offered, and
  that is an assertion on `provider.calls[0]`, not on a model's mood. It can also be told to fail
  or to be slow, which is how the unhappy paths are covered without waiting 20 s for a real one.
- Trade-offs:
  - Three implementations of everything, and a feature's behaviour against a real model is still
    unproven by the test suite. `scripts/smoke_llm.py` is the answer to that and is run by hand.
  - The protocol is the smallest thing all three can do. A provider-specific feature - Gemini's
    context caching, say - has nowhere to live without widening it for everybody.

## D93: An embedding is 768 numbers of unit length, and a short one is refused rather than padded (2026-12-17, task H-023)

- Context: the `vector` columns in `ai.kb_chunks` and `ai.ticket_embeddings` are 768 wide. Gemini's
  embedding models answer with 3072 numbers by default; `nomic-embed-text` on Ollama answers with
  768; the fake provider can produce whatever it likes.
- Decision: one function, `fit_to_dimensions`, that every provider's answer goes through.
  Longer is truncated to the first 768 values; **shorter raises an `LLMError`**; the result is
  always normalised to unit length. 768 is a constant in the code, not a setting.
- Why truncation is safe here, checked rather than assumed: Google's embeddings documentation says
  both current models output 3072 by default and that it "can be truncated to a smaller size
  without losing quality", recommending 768, 1536 or 3072. The request asks for 768 as well, so the
  truncation is belt and braces rather than the main mechanism.
- Why a short vector is refused: padding produces a vector of the right length that means something
  else. The database would accept it and every similarity search afterwards would be quietly wrong,
  which is much worse than a failed call - a failed call is recorded in `ai.llm_calls` and shows up.
- What is in the list is checked, not assumed. Ollama's answer is plain JSON rather than a typed
  model, so a null or a string among the numbers would otherwise reach the arithmetic and come out
  as a `TypeError` - a 500 with a stack trace, when every failure of a provider is meant to reach
  the caller as a 503. The check belongs here rather than in Ollama's provider so that it covers
  any provider added later.
- Why unit length, always: pgvector's cosine distance works on any scale, but storing unit vectors
  keeps the comparison cheap and means two embeddings from two providers are on the same scale. It
  also matters that `gemini-embedding-001` does **not** renormalise after truncation while
  `gemini-embedding-2` does - doing it here means the service does not depend on which was used.
- Why not an `EMBEDDING_DIM` environment variable, which I had on my own list of settings: a database
  holding 768-wide vectors cannot be told to accept another width by a variable. It would be a
  setting with exactly one correct value, which is a trap rather than a setting. It is reported by
  `GET /v1/meta` instead, so a caller can check rather than configure.
- Trade-off: a provider whose model genuinely produces 1024 numbers that are not Matryoshka-ordered
  would be silently truncated into something weaker. Nothing in `.env.example` is such a model, and
  the alternative - refusing - would mean a provider that cannot be used at all.

## D94: Recording a call is the provider a feature is given, not something a feature remembers (2026-12-17, task H-023)

- Context: `ai.llm_calls` has one row per call. A record that depends on every caller remembering
  to write it is not a record.
- Decision: `RecordedProvider` is itself an `LLMProvider`. It is constructed with the feature name,
  times the call, writes exactly one row either way, and applies the deadline. A feature is handed
  one of these and holds nothing else, so a call it does not record is a call it cannot make, and
  it cannot record a call as a different feature.
- Where the deadline lives, and why here: 20 s for a generation and 10 s for an embedding, applied
  with `asyncio.timeout` in this one place rather than in three providers. All three therefore give
  up at the same moment, and the row that records a timeout is written by the code that caused it.
  Each provider *also* passes its own timeout to its client, because that is what actually closes
  the socket - without it the work carries on unread.
- `CancelledError` is deliberately **not** caught. `asyncio.timeout` raises `TimeoutError`; a client
  that hung up raises `CancelledError`. Catching the second would put a timeout in the table for
  every abandoned request, and the table's whole value is that a timeout in it means the model was
  slow.
- Recording may never break the call: every exception from the write is caught, logged at ERROR
  with the kind and the message, and the answer returned anyway. Observability that can take the
  service down is worse than no observability. There is a test with a call log that always fails,
  asserting both that the answer still comes back and that the log complains - swallowed silently
  it would be the same as not recording at all.
- The write has a 2 s deadline of its own, which took a second look to find: catching every
  exception stops a *failed* write from breaking the call, but not a *slow* one. The connection
  pool waits 30 s for a connection, and by the time the row is written the call's own 20 s is
  already spent - so a saturated pool would hold a good answer until well past the 25 s at which
  the backend has stopped listening, and the answer would be thrown away because of the record of
  it. Two seconds is far longer than one INSERT needs and short enough that it cannot cost the
  caller their answer.
- An embedding is recorded under the feature `embed` whatever asked for it, because an embedding
  costs and fails separately from the feature that wanted it: a slow reply because its retrieval
  was slow is a different problem from a slow reply because the model was.
- Trade-offs:
  - A row is written on the request's own path, so every call pays one small insert. Measured
    against a 20-second deadline that is nothing, and a background queue would be a queue to lose
    rows in.
  - The feature name is fixed when the provider is handed over, so a feature that legitimately
    makes two kinds of call needs two wrapped providers. That is the price of making the mistake
    unavailable rather than merely discouraged.

## D95: The two real providers are tested through a mock transport, not a mocked SDK (2026-12-17, task H-023)

- Context: the providers must be tested without a network. The usual answer is to mock the SDK,
  which tests that my code calls a mock the way I wrote the mock.
- Decision: both providers take an optional HTTP transport. The Gemini tests pass
  `httpx2.MockTransport` through `HttpOptions(httpx_async_client=...)`, so Google's own code builds
  and serialises the request and parses the answer; the Ollama tests do the same with its client.
  The tests then assert on the JSON body that would have gone over the wire.
- Why it is worth the extra work: an SDK release that changes the shape of the request fails these
  tests instead of failing in production. Three things it caught before a line of provider code was
  written, none of which a mocked SDK would have shown:
  - `embed_content` handed a list of plain strings sends them as **one** document with several
    parts and returns **one** embedding. Each text now goes in a `Content` of its own, with a test
    that counts the requests.
  - reading `.text` off an answer that also holds a function call emits a warning, and this project
    runs pytest with `filterwarnings = ["error"]`, so that warning is a test failure. The provider
    reads `candidates[0].content.parts` directly, which is what the warning asks for anyway.
  - the SDK retries a failed call three times with a growing delay. This service has 20 seconds in
    total and the backend waits 25, so retries are time spent on an answer nobody is listening for.
    `HttpRetryOptions(attempts=1)`, with a test that counts the attempts.
- Trade-off: the tests know the provider's wire format, which is a lower level than "it returns the
  text". That is the point - the wire format is the contract with the provider, and it is the thing
  that breaks silently.

## D96: `ai.llm_calls` makes a failure explain itself (2026-12-17, task H-023)

- Context: migration `V16`, in the backend, because the backend owns every migration and the
  database keeps a single history (D-architecture). The AI service is the only thing that writes it.
- Decision: besides the columns the service writes, the table has CHECK constraints -
  `feature` and `provider` against exactly the names the service uses, non-negative latency and
  tokens, a non-blank model, and `success <> (error IS NOT NULL)`: a failure must carry a reason and
  a success must not. One index, `(created_at DESC, id DESC)`, because every question this table
  answers starts with a stretch of time.
- Why that last constraint: a row saying only that something went wrong explains nothing, and
  explaining is the whole point of the table. The service always has a reason, because it is the
  thing that caught the error. The mirror case - a successful call carrying an error - means the
  writer is confused, and silently storing it would make every count of failures wrong.
- How the promise across two languages is kept: `tests/test_llm_call_log.py` applies
  `V1__baseline.sql` and `V16__create_llm_calls.sql` to a real database with Testcontainers and then
  writes through the service's own call log, including every feature and provider name. A name added
  in Python without the migration to match fails there. The AI service's CI path filter now lists
  the migration folder for the same reason.
- No foreign key to a ticket, on purpose: a call belongs to a feature, not to a row, and the record
  of what the service did should outlive the ticket it was about.
- Trade-off: the CHECK constraints mean a new feature or provider needs a migration as well as
  code. For a list that changes once a milestone, having the database refuse a name nothing can read
  is worth more than the convenience.

## D97: `/health` names the provider without checking it, and `/v1/meta` reads the prompt versions off the files (2026-12-17, task H-023)

- Context: `/health` was always meant to carry a `provider` field, and `/v1/meta` to report the provider, the
  models and the prompt versions. H-022 deliberately shipped `/health` without the field rather than
  one that always said the same thing.
- Decision: `/health` reports `provider` as a **name**, not as a check. `/v1/meta` reports the
  provider, both models, `embeddingDimensions`, and `promptVersions` read off `app/prompts/` with a
  regular expression - newest version per feature, sorted as numbers so v10 is newer than v9.
- Why naming and not checking: asking the provider whether it is alive would spend a call, and
  quota, on every health check several times a minute, for an answer already stale when a real
  request arrives - and would turn the container unhealthy whenever Google was busy. The question
  the field actually answers is the useful one: *which provider is this running with?* A deployment
  that quietly came up on the scripted provider would otherwise look perfectly healthy while
  answering every AI feature from a script.
- A setting holding nothing but spaces counts as missing. `env_ignore_empty` only drops a value
  that is exactly empty, so `GEMINI_CHAT_MODEL=<space>` would otherwise survive as `""` - and an
  empty model name passes every "is it set?" check, starts the service, is reported as healthy,
  advertises `"chat": ""` on `/v1/meta`, and fails every call at the provider. Worse, the failure
  row would carry an empty model, which the table's own non-blank check refuses, and because a
  write that fails may never break the call, no row would be written at all: the one table that
  would explain the outage would be the one thing guaranteed empty. A trailing space in `.env` is
  one keystroke, so it is handled at the edge where the value is read.
- Why the prompt versions are read off the folder: a feature that adds `classify_v2.md` is reported
  without anybody remembering to change a list. There are no feature prompts yet, and `/v1/meta`
  answers `{}` rather than inventing a version - something would believe it. H-040 needs this field
  for EvalKit, so it is worth it being derived rather than maintained.
- Why a prompt change is a new file and never an edit: the version is recorded against every row in
  `ai.llm_calls`, so an edited `classify_v1.md` would make every row naming it a little bit false.
- Trade-off: `/v1/meta` needs the shared secret, like every route under `/v1`, so it cannot be read
  from a browser without one. It names models and prompt versions, which is more than a stranger
  needs to know about a deployment.

## D98: The backend waits longer for the AI service than the AI service waits for the model (2026-12-17, task H-024)

- Context: the AI service gives up on a generation after 20 seconds and on an embedding after 10
  (D92), answers `503 {"code": "AI_UNAVAILABLE"}` itself, and writes one `ai.llm_calls` row saying
  which model stalled (D96). The backend's own client has to pick a number too.
- Decision: 25 seconds, as a constant in `AiClient` and deliberately **not** a setting. The connect
  timeout is 5 seconds, which is a different question and gets a different answer.
- Why longer, and why that is the whole point: whoever gives up first is the one who gets to explain
  what happened. Let the AI service hit its own deadline and three useful things happen - it answers
  with a code, it records which model timed out, and it stops talking to the model. Cut the socket
  from the backend first and all three are lost: the backend sees a dead socket and can only guess,
  the one table that would explain the outage has no row, and the service carries on spending quota
  on an answer nobody is waiting for. Five seconds is enough headroom for the service to notice,
  record and answer.
- Why not a setting: a deployment able to lower it to 15 seconds could invert that ordering by
  accident, and the symptom - occasional timeouts that no recorded call explains - is a miserable
  thing to debug. The 20 seconds it has to stay above is in another service's code, so the
  relationship cannot be checked at startup; it is checked by a test that asserts the two numbers
  against each other, and by the comment that says why.
- Why the connect timeout is short: an address nothing is listening on is a mistake in the
  configuration or a service that is down, and neither gets better by waiting 25 seconds. It also
  means the startup probe (D102) and any feature fail fast and clearly when the service is simply
  not there.
- Trade-off: a request can hold a thread for 25 seconds, so a slow AI service and enough concurrent
  AI requests could use up Tomcat's threads. The per-user limit (D100) bounds how fast one account
  can create them, and H-025 onwards runs this work after the commit on a pool of its own rather
  than on the request thread.

## D99: One exception and one code for every way an AI call can fail (2026-12-17, task H-024)

- Context: a call to the AI service can fail in at least six ways - nothing listening, no answer in
  time, a `5xx`, a `401` because the shared secret is wrong, another `4xx`, and a body that will not
  parse. `ErrorCode.AI_UNAVAILABLE` has existed since the error codes were written.
- Decision: all of them come out of `AiClient` as one `AiUnavailableException`, which the existing
  `@RestControllerAdvice` turns into `503` with `"code": "AI_UNAVAILABLE"`. The detail is one of five
  fixed sentences; the cause is attached for whoever catches it and is logged where it happened,
  with the status, the path and the kind of failure.
- Why one: the caller's options are the same in every case - carry on without the AI, or try again
  later - so a client choosing between six codes would write the same branch six times. The
  differences matter to whoever reads the log, and that is where they are.
- What the caller is never told: the AI service's address, a class name, a status, or a line of a
  stack. Those are the things that turn an error message into a map of the inside of a system. The
  message is built from the fixed texts only, never from another library's message, because a parser
  or an HTTP client will happily put the rejected value or the URL in its own.
- Why a wrong secret says the same as any other rejection: which of them it was is a matter for
  whoever can read the log, not for the person who asked for a suggested reply. The log says
  exactly what to check - that `AI_INTERNAL_TOKEN` and `INTERNAL_TOKEN` hold the same value - and
  prints neither half of it, because printing either puts a secret in the log.
- A `200` with an empty body is treated as unreadable rather than as success with nothing in it: a
  feature handed `null` would store "the model said nothing" as though it were an answer.
- Trade-off: a client cannot tell "too slow" from "down" without reading the detail text, and the
  detail text is English prose rather than a stable identifier. If that ever matters, the honest fix
  is a second property on the body, not six codes.

## D100: The AI limit counts per user, the login limit counts per address (2026-12-17, task H-024)

- Context: `LoginRateLimiter` (D14) counts per pair of client address and email, and D76 established
  that the address the backend can read on this platform is not reliably the visitor's - the proxy
  answers from a pool, which left the login limit counting nothing at all until the CDN's own header
  could be trusted (D78). Every AI call spends a provider's quota that the whole institute shares.
- Decision: `AiRateLimiter`, the same fixed-window shape as the login limit, 20 requests per minute
  keyed on the **authenticated user id**, configurable through
  `helpdesk.ai.rate-limit.max-requests` and `helpdesk.ai.rate-limit.window`
  (`AI_RATE_LIMIT_MAX_REQUESTS`, `AI_RATE_LIMIT_WINDOW`).
- Why the user id and not the address: it sidesteps D76 entirely. The id comes from a token the
  backend verified itself, it does not change with the network, it is not shared by a college's
  whole campus, and it is exactly the thing being limited - an *account's* share of a quota. The
  login limit cannot use it, because a login has no authenticated user yet; every AI call does. This
  is also the per-account limit D14 rejected, and the reason it rejected it does not apply here:
  locking somebody out of their own account is a real harm, and making them wait a minute for a
  second summary of the same ticket is not.
- Why 20 a minute: far above real use, which is the point. An agent working a queue might ask for a
  reply, a summary and similar tickets on a handful of tickets a minute. The limit is invisible
  until something is wrong - a stuck page retrying, a script, a bored person on the refresh button -
  and then it stops at one account rather than at the service. It is a setting because a free tier's
  real ceiling is a fact about a deployment, not about this code.
- Why it is separate from `LoginRateLimiter` rather than a shared abstraction: two users of the same
  algorithm is not yet three, and extracting it would mean changing `auth`, which is the one package
  where a change costs a security review. Worth revisiting when a third limit appears.
- Trade-off: the state is in memory, so it is per instance and lost on restart, exactly as D14 says
  of the login limit. A second instance would double the allowance - and for a quota that is a worse
  trade than it is for password guessing, because the quota is real money. That is the first thing
  to move to Redis or a table if this ever runs twice.

## D101: Calling the AI while it is switched off is a bug, not an outage (2026-12-17, task H-024)

- Context: `AI_ENABLED=false` has to mean no HTTP call is attempted at all. What a feature gets if it
  calls anyway was an open question.
- Decision: with the AI off, `AiClient` holds no client object, so there is nothing to call with;
  calling throws `AiDisabledException`, an `IllegalStateException`, which the advice logs with its
  stack trace and answers as a plain `500`. A feature asks `AiClient.isEnabled()` first and does its
  non-AI work when the answer is no.
- Why not `503 AI_UNAVAILABLE`: that sentence means "the service is away, try again later". A
  mistake in this codebase would then sit behind a message inviting the user to retry for ever, on a
  deployment where there is nothing to retry. A 500 with a stack trace naming the path is seen by a
  developer on the first run.
- Why not return nothing: it is the worst of the three. A feature handed `null` or an empty
  suggestion goes on to store it, set `ai_suggestion_status`, and write an event, and the ticket then
  carries an answer that no model ever gave.
- Why the absence of the client rather than a check at the top of the method: a check can be
  forgotten by the next method added to the class. No object means the call cannot be made, and the
  test points a disabled client at a *working* stub service with a *working* stub and shows that
  nothing reaches it - which is the difference between "no call is attempted" and "there happened to
  be nowhere to call".
- Trade-off: `isEnabled()` is a condition every AI feature has to remember to ask. That is the price
  of the switch meaning something; the exception is what makes forgetting it loud.

## D102: The backend asks the AI service which provider it is running, and says so in its own log (2026-12-17, task H-024)

- Context: D97 put `provider` on the AI service's `/health` and `/v1/meta` so that a service running
  the scripted provider cannot be mistaken for one talking to a real model. That only helps somebody
  reading the *AI service's* output.
- Decision: when the AI is on, the backend calls `GET /v1/meta` once after it is ready and logs the
  provider, the chat model, the embedding width and the prompt versions, with a warning of its own
  when the answer is `fake`.
- Why: the backend's log is where somebody looks first, and from the backend's side a service
  answering from a script is indistinguishable from one talking to a model - the calls succeed, the
  suggestions arrive, and they are nonsense. One line at startup turns a silent wrong configuration
  into a visible one.
- Why it cannot break the start: it runs on a daemon thread after `ApplicationReadyEvent`, and every
  failure becomes a warning saying the backend has started anyway. The AI service is a separate
  deployment and being down is a normal state of affairs; a backend that refused to start without it
  would make an optional dependency a required one.
- Trade-off: the answer is from startup and is never refreshed, so restarting the AI service onto
  another provider leaves a stale line in the backend's log. Reporting it on an endpoint of the
  backend's own would be better, and belongs with the admin usage page in H-038.

## D103: The AI client speaks HTTP/1.1, pinned (2026-12-17, task H-024)

- Context: `AiClient` is built on a `java.net.http.HttpClient`, whose default version is HTTP/2. The
  AI service is reached over a plain `http://` address on an internal hop.
- Decision: pin the client to `HTTP_1_1`.
- Why, and this is a bug that was actually caught rather than a precaution: over cleartext the JDK
  client does not simply speak HTTP/2. It sends the first request as HTTP/1.1 with an
  `Upgrade: h2c` header - and an upgrade request is not allowed to carry a body. Against a server
  that accepts the upgrade the first POST comes back as `Received RST_STREAM: Stream cancelled`,
  which the backend can only report as a transport failure it knows nothing about. Every GET worked
  perfectly throughout, so this hid until a test was written for the POST path; every AI feature
  from classification onwards is a POST, so it would have surfaced in a task about classification
  looking like a mysterious network fault.
- Why nothing is lost: the AI service is uvicorn, which speaks only HTTP/1.1 anyway, so HTTP/2 was
  never going to be negotiated with it in the first place - the hazard is a proxy in between that
  does accept h2c. The hop is short and internal, the calls are a handful of sequential ones, so
  multiplexing buys nothing, and the upgrade negotiation costs a round trip on every new connection.
- The lesson kept with it: a code path that is structurally different needs its own test even when
  it shares all the plumbing. Reading an answer and writing a body share the client, the converter
  and the error handling here - and not the transport.

## D104: Classifying a ticket is three transactions, and PENDING is committed before the call (2026-12-17, task H-025)

- Context: a new ticket is classified by a background thread that loads the ticket, calls the AI
  service over HTTP, and writes what came back. The call is allowed up to 25 seconds.
- Decision: three transactions, with the call in none of them. The first marks the ticket `PENDING`
  and commits. The call then runs holding no database resources. A third writes the outcome.
- Why PENDING has to be committed first: without it, a crash, a redeploy or a hard timeout in the
  middle of a call leaves the ticket at `NONE` for ever, and nobody can tell a ticket that was never
  asked about from one that was asked about and died trying. With it, a ticket stuck at `PENDING` is
  a visible, countable thing - and in H-038's usage page, a number worth showing.
- Why the call holds no transaction: a connection held open for 25 seconds is a connection out of a
  pool of ten. A handful of tickets created together would be enough to starve every request in the
  application of a database connection while a model thinks.
- Trade-off: three transactions mean three round trips and a ticket that is read twice, and the
  ticket can change between them. That is handled rather than prevented, see D105.

## D105: A suggestion is not a change to the ticket, so it does not raise the version - and loses a clash (2026-12-17, task H-025)

- Context: the five `ai_*` columns live on `tickets`, which carries a `@Version` for optimistic
  locking. The background thread writes them in a transaction of its own, while an agent may be part
  way through editing the same row.
- Decision: the five fields are `@OptimisticLock(excluded = true)`, like `updated_at` already is. A
  suggestion arriving does not raise the version. When the write loses a race against somebody
  else's change, the suggestion is dropped with a warning and the ticket is left at `PENDING`.
- Why excluded: a suggestion is something the application noticed about the ticket, not a change
  somebody made to it. If it raised the version, an agent who opened the ticket a second before the
  AI answered would have their save refused with "someone else changed this in the meantime" - and
  nobody did. That is a robot having an opinion, not a conflict.
- Why the suggestion loses rather than retries: the version is still in the UPDATE's WHERE clause,
  so a concurrent change still makes the write fail, which is what makes the clash visible at all. At
  that point the agent knows more than the model, the ticket they changed may no longer be the
  ticket that was classified, and a stale suggestion is worth less than a failed save. Retrying would
  mean re-reading and re-deciding on a ticket whose text may have changed, for a suggestion nobody is
  waiting for.
- Trade-off: a ticket can be left at `PENDING` with no suggestion and nothing else coming. It is not
  retried today. `FAILED` would be a lie - nothing failed - so `PENDING` is the honest state, and the
  warning names the ticket for anybody who wants to ask again.
- Accepting a suggestion *does* raise the version, because that changes the category and the
  priority, which are the ticket itself.

## D106: The model's answer is checked before it is believed (2026-12-17, task H-025)

- Context: the AI service asks for an answer in a fixed JSON shape and the provider is told to follow
  a schema. A schema is a request, not a guarantee, and the answer decides what a ticket looks like.
- Decision: the AI service checks every field, and repairs what can honestly be repaired while
  refusing what cannot. A category id it was never offered becomes `null`. A confidence outside 0 to
  1 is brought into range. Reasoning longer than 500 characters is cut. A priority that is not one of
  the four, or a confidence that is missing or not a number, is refused as `LLMRefusedError` - which
  the backend sees as a service that could not answer, and the ticket becomes `FAILED`.
- Why repair some and refuse others: a hallucinated category and an out-of-range confidence have an
  obvious honest reading ("it chose nothing I offered", "it is as sure as it is possible to be"). An
  unknown priority does not. Defaulting it to `MEDIUM` would put a value on somebody's ticket that
  nothing stands behind, and `MEDIUM` is indistinguishable from a real answer afterwards.
- Why it is checked twice: the backend's `ClassifyResult` clamps and rounds again on arrival. Not
  distrust of the other service, but the rule that a value crossing a network is input - and
  `ai_confidence` is `numeric(4,3)`, so a value the database would reject costs a whole
  classification for something that could have been rounded.

## D107: A classification the system started does not count against the per-user AI rate limit (2026-12-17, task H-025)

- Context: H-024 added `AiRateLimiter`, 20 AI requests a minute keyed on the signed-in user's id.
  Classification is started by the application when a ticket is created, not by anybody asking for it.
- Decision: it is not counted. `AiRateLimiter` is used only by the endpoints where a user asks the
  AI for something themselves.
- Why: the limiter exists to stop one account burning the shared quota, and it is keyed on a user id
  this call does not have. Counting it against the customer who created the ticket would be worse
  than not counting it - their own later use of the AI assistant would be refused because of work
  they never asked for and cannot see.
- What holds it back instead: ticket creation has its own limits, and the AI pool is two threads with
  a bounded queue, so the rate of classification is the rate of ticket creation and no more.
- Trade-off: a flood of created tickets is a flood of model calls, with nothing per-user in the way.
  A global cap on AI spending is a real gap and belongs with the usage page in H-038.

## D108: `AI_SUGGESTION_ACCEPTED` means a person agreed (2026-12-17, task H-025)

- Context: a suggestion can be applied to a ticket in two ways - an agent accepts it, or
  `ai.auto_apply_classification` applies a confident one with nobody looking.
- Decision: only the agent's acceptance writes `AI_SUGGESTION_ACCEPTED`. Auto-apply writes
  `AI_CLASSIFIED` and then `CATEGORY_CHANGED` and `PRIORITY_CHANGED` with a null actor, and no
  acceptance event.
- Why: the acceptance rate is the measure of whether the classification is any good, and it is only
  worth anything if it counts people agreeing. If switching a setting on counted as agreement, the
  number would go up the moment somebody stopped checking - exactly backwards.
- The null actor is the same point from the other side: the audit log says the system changed the
  category, and does not put an agent's name against a decision they never made.

## D109: Auto-apply needs all three conditions, and an inactive category is a fourth way to stop (2026-12-17, task H-025)

- Context: `ai.auto_apply_classification` lets a confident suggestion be applied without anybody
  accepting it.
- Decision: it applies only when the setting is on **and** the customer chose no category themselves
  **and** the confidence is at least 0.85. Separately, if the suggested category has been switched
  off between the suggestion and the write, nothing is applied and the suggestion stays `SUGGESTED`.
- Why each: the setting is the admin's consent. The customer's own choice is not overruled by a
  machine, however sure the machine is - they know what they asked about. 0.85 is the line between a
  suggestion worth acting on unseen and one worth a glance.
- Why the inactive category is a guard and not a fourth condition: an admin switching a category off
  means it should stop being used, and applying it anyway would put a ticket in a category that is
  not on offer. Leaving the suggestion as `SUGGESTED` means an agent still sees what the AI thought;
  accepting it then answers `409 CONFLICT`, which is the truth - the category is gone.

## D110: Turning a suggestion down changes the ticket's state but writes no history (2026-12-17, task H-025)

- Context: `ticket_events` records what happened to a ticket, and a guard test requires every
  endpoint that changes a ticket to leave a trace.
- Decision: rejecting a suggestion sets `ai_suggestion_status` to `REJECTED`, keeps the suggested
  values, and writes no event. It is listed in the guard as the one endpoint that deliberately
  writes none.
- Why: nothing happened to the ticket. Its category, priority, status and text are exactly what they
  were; what changed is only what the application still has to offer about it. An entry saying "an
  agent disagreed with a robot" is not part of a ticket's story.
- Why the suggested values are kept: so the UI can still show what was turned down, and so the share
  of suggestions people accept can be counted at all - a rejection that erased itself would leave
  only the accepted ones to count.
- Trade-off: who rejected it, and when, is not recorded, so an agent cannot be asked about it later.
  Recording it would need an `AI_SUGGESTION_REJECTED` type, which means a migration extending the
  `ticket_events` type constraint; worth doing when somebody actually wants the number, not before.

## D111: With no categories to choose from, the model is not asked (2026-12-17, task H-025)

- Context: `POST /v1/classify` is sent the categories it may choose from. A helpdesk with every
  category switched off sends an empty list.
- Decision: an empty list is legal and is answered without calling the model at all - no category, a
  priority of `MEDIUM`, a confidence of 0, and a sentence saying why.
- Why: there is no answer the model could give to "choose one of these: (nothing)" that is worth
  paying for, and asking it would invite exactly the hallucinated id the checks then have to throw
  away. The priority could in principle still be judged, but a call whose only useful output is one
  enum value is not worth the 25-second budget and the quota.
- Trade-off: a suggestion with a confidence of 0 is stored as if the model had been unsure, rather
  than as "nothing was asked". The status is still `SUGGESTED`, so an agent sees it and can act on it.

## D112: A recorded call says the model answered, even when the answer was useless (2026-12-17, task H-025)

- Context: `RecordedProvider` writes one `ai.llm_calls` row per call, with `success` and a duration.
  The feature then checks the answer and may refuse it.
- Decision: a call whose answer is later refused is still recorded as a successful call. The refusal
  shows up in the log and in the `503` the backend gets, not in the row.
- Why: the row is about the call to the model - it was made, it cost tokens and seconds, and it came
  back. Marking it failed would make the usage figures wrong in the direction that matters, by
  hiding spend that really happened. Whether the answer was usable is the feature's own judgement,
  made after the provider was done.
- Trade-off: "how often does the model answer something we cannot use?" cannot be asked of
  `ai.llm_calls` today. A column for it is a migration, and H-038 is where the question will first be
  asked in earnest.

## D113: Indexing keeps one request and gets a wait of its own, computed from a cap on text (2026-12-18, task H-026)

- Context: the backend gives an AI call 25 seconds, which was sized for classifying one short ticket.
  Indexing a document embeds every chunk of it, so a large file is minutes rather than seconds.
  `POST` the file and wait for the chunk count would time out and be reported as `AI_UNAVAILABLE` -
  an outage, when nothing is wrong.
- Decision: keep the simple request-and-answer shape and give the indexing path its own wait,
  `AiClient.KB_INGEST_READ_TIMEOUT` (110 s) against the AI service's own `INGEST_TIMEOUT_SECONDS`
  (105 s), both named so that nobody reuses them for a request somebody is waiting for. The AI
  service **computes** its deadline rather than declaring it: the largest document it will read is
  100,000 characters, the smallest a chunk can advance is 400 of them, so 250 chunks at worst, 8
  batches of 32, 10 seconds a batch, plus 25 seconds for reading and storing. Guard tests hold the
  deadline and the caps together, so lifting a cap without lifting the deadline fails a test.
- Why: the asynchrony a person needs already exists one layer up. The document is stored and
  committed as `PENDING` and the admin is answered at once; the call is made afterwards on
  `kbExecutor`, so a long wait costs one background thread and nothing else. A `202` and a job table
  would add a second way of saying "not finished yet" next to the `status` column that already says
  it. The cap is on **text** and not only on bytes, because a 2 MB compressed PDF can hold far more
  text than a 10 MB one, so the byte limit cannot bound the work; the character cap is checked as
  soon as the text is extracted, and PDF pages stop being read once it is passed.
- Trade-off: a document holding more than 100,000 characters is refused rather than indexed slowly,
  and the admin is told to split it. A whole-prospectus upload is therefore not supported today.
  Raising the cap means raising both deadlines, which the guard tests will say out loud.

## D114: Chunks of about 1200 characters with 200 of overlap (2026-12-18, task H-026)

- Context: a document has to be cut into pieces small enough to embed and search, and the cut
  decides what a search can find.
- Decision: at most 1200 characters a chunk, never fewer than 600 unless the document itself is
  shorter, and each chunk starts 200 characters before the previous one ended. Cuts are made at a
  paragraph break where there is one within reach, otherwise at the end of a sentence, otherwise at
  the limit.
- Why: 1200 characters is three or four paragraphs of a policy document - one rule and its
  conditions, which is the unit a question is usually about. Smaller chunks match a phrase but lose
  the condition attached to it; larger ones dilute the embedding, so the one sentence that answers
  the question stops standing out. The overlap exists because the answer to a question often sits
  across a cut: without it, a rule split between two chunks is in neither of them whole. 200 is a
  sentence or two - enough to carry the join, small enough that about a sixth of the text is stored
  twice.
- Trade-off: the overlap costs storage and one extra embedding for roughly every sixth chunk, and a
  search can return two chunks that say the same thing. Both are cheaper than a missed answer.

## D115: Cosine and not L2 for the chunk index (2026-12-18, task H-026)

- Context: the HNSW index on `ai.kb_chunks.embedding` must name an operator class, and pgvector
  offers `vector_cosine_ops` and `vector_l2_ops` among others.
- Decision: `vector_cosine_ops`.
- Why: the vectors are unit length, because `fit_to_dimensions` normalises every one of them, and for
  unit vectors cosine and L2 put results in the same order - so this is not a decision about which
  answers come back. It is a decision about the number that comes back with them. Cosine similarity
  runs from 0 to 1, which is the scale a minimum score can be written on and a person can read; an L2
  distance is an unbounded number that means nothing without the data. It is also the choice that
  stays correct if a provider that does not normalise is ever added, where the two orderings would
  part company.
- Trade-off: none that has shown up. Cosine costs a little more arithmetic per comparison than the
  inner product on normalised vectors; at a few thousand chunks that is not measurable.

## D116: The database's cascade is what deletes a document's chunks (2026-12-18, task H-026)

- Context: chunks can be removed in two places - the foreign key from `ai.kb_chunks` to
  `kb_documents` with `ON DELETE CASCADE`, and the AI service's `DELETE /v1/kb/documents/{id}`.
- Decision: the cascade is the authoritative one. Deleting a document does not call the AI service at
  all. The route stays, documented as the repair tool it is: clearing a document's chunks while the
  document itself stays.
- Why: the cascade runs inside the same transaction as the delete, so by the time the delete has
  committed the chunks are already gone - there is no window in which a document is gone and its
  chunks are not. A second thing doing the same job is a second thing that can fail, be skipped, or
  disagree, and "indexing was cleaned up over there as well" is exactly the kind of fact nobody
  checks until a search returns a quote from a document that no longer exists.
- Trade-off: the AI service's delete route is not exercised by the application, only by its own
  tests, so it could rot. It is small enough that this is acceptable, and H-027 will use the same
  table from the other side.
