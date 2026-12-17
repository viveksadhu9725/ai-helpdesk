# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Added

- An AI service in `ai-service/`: a FastAPI application on Python 3.12 that will hold the classification, retrieval and assistant features. It runs, reports its health and guards its routes; the AI features themselves come next, and the backend does not call it yet.
- `GET /health` on the AI service answers `{"status":"up","db":true}`, and `503` with `"status":"down"` while the database does not answer. It is public, because the container's own health check and the hosting platform both call it and neither has a token.
- Every other route on the AI service requires the secret it shares with the backend in an `X-Internal-Token` header, compared in constant time, and answers `401` with `{"code":"UNAUTHORIZED"}` without it. The guard is set on the router, so a route added later is protected by being added at all.
- The AI service refuses to start when `DATABASE_URL`, `INTERNAL_TOKEN` or `BACKEND_URL` is missing or empty, naming every one of them at once and what each is for, and never repeating a value. Its settings come from the environment and, while working locally, from `.env`.
- The AI service shares the backend's database through a psycopg 3 pool that holds no connection while the service is idle, so a database that suspends itself leaves nothing behind to go stale. Every connection is taught the `vector` type, ready for the embeddings in the next steps.
- The AI service ships as a container image: two stages, non-root, both base images pinned by version and digest, and a health check that reads `/health`'s body rather than trusting its status code. `docker compose --profile full up` now starts it beside the backend.
- CI runs the AI service's checks on every pull request that touches it: the exact versions from `uv.lock`, then `ruff check`, `ruff format --check` and the whole test suite, including the tests that start PostgreSQL with Testcontainers.
- The AI service can talk to a language model. One protocol - write me something, write me something and tell me which tool to call, turn this text into numbers - with three implementations behind it: Google's Gemini through the official `google-genai` SDK, a model running on your own machine through Ollama's HTTP API, and a scripted one that reaches nothing and is what the whole test suite runs against.
- `LLM_PROVIDER` chooses between them (`gemini`, `ollama`, `fake`), and any other value stops the service at startup naming the variable and the three it accepts. A provider chosen without its key or its model names stops the start the same way, and a setting holding nothing but spaces counts as missing rather than as a value - a trailing space in `.env` is one keystroke, and an empty model name would otherwise start a service that reports itself healthy and answers nothing. No model name is a default in the code: which models exist and which are free changes, so a change of model is a change of environment rather than a release.
- An embedding is always 768 numbers of unit length whichever provider produced it, because that is the width of the `vector` columns. A longer one is truncated, and a shorter one is refused rather than padded: 768 numbers that are not an embedding would be accepted by the database and quietly spoil every search afterwards.
- Every call to a model goes through one wrapper that times it and writes a row to `ai.llm_calls` - the feature, the provider, the model that answered, the prompt version, the latency, the tokens, and on a failure which kind it was. Failed calls are recorded too, and a write that fails is logged and the answer returned anyway: observability that can take the service down is worse than none.
- `ai.llm_calls`, created by the backend's Flyway migration `V16` because the backend owns every migration and the database keeps a single history. A row must carry a reason when it failed and none when it worked, and its feature and provider are both checked against the names the service actually uses.
- A generation gives up after 20 seconds and an embedding after 10, in one place for all three providers. Either way the caller gets `503` with `{"code":"AI_UNAVAILABLE"}`, through a handler registered once for the whole service so that no route can forget it.
- `GET /v1/meta` on the AI service reports the provider, its two models, how many numbers an embedding has, and the newest version of each feature's prompt, read off the prompt folder rather than from a list somebody has to keep in step. There are no feature prompts yet and it says so with an empty object instead of inventing one.
- `ai-service/scripts/smoke_llm.py` makes four real calls to a real provider - a sentence, JSON that fits a schema, a tool call and an embedding - and prints what came back, so a key, a model name and a quota can be checked before a feature depends on them. It is never run by the tests or by CI, names the variable to set when there is no key, and refuses to run against the scripted provider.

### Changed

- `GET /health` on the AI service now also reports `provider`, a field I deliberately left out while there was no real provider to name. It names the provider without checking it: asking the model would spend quota on every health check, several times a minute, for an answer that is already stale when a real request arrives. What the field is for is the question it does answer - a deployment that quietly came up on the scripted provider would otherwise look perfectly healthy while answering every AI feature from a script.
- The AI service's CI path filter now also lists `backend/src/main/resources/db/migration/**`. Its tests apply the backend's own migrations to a real database and then write through the service's call log, because the shape of `ai.llm_calls` is a promise made in SQL and kept in Python, and a migration changed without running them is a table the service can no longer write to.
- The backend's CI path filter now lists `.env.example`. `DemoPropertiesTest` reads that file, so a pull request touching only it used to skip the whole backend job while `ci-ok` went green - the same hole I closed earlier for `scripts/**` and `render.yaml`.
- `AI_INTERNAL_TOKEN` and `INTERNAL_TOKEN` are empty in `.env.example` instead of carrying a placeholder that works. The value is the AI service's only authentication, and one published in the repository would let anybody who can reach the service call it; `.env.example` now says how to generate one, as it already did for the signing key.
- `ci-ok`, the one required check, no longer treats a skipped job as fine on its own. It compares every job's result with what the path filter decided, so a job that had to run and did not fails the check instead of merging with a green tick beside it.

## [0.1.0] - 2026-12-16

The first release: the backend of a helpdesk, running on the internet with demo data anybody can sign into. Tickets with an SLA, roles that actually restrict what you can see, email notifications, reports, and an OpenAPI document you can drive the whole thing from.

### Added

- Every request now has a correlation id. It is taken from an `X-Correlation-Id` request header when the caller sends one and generated otherwise, comes back on every response in the same header, appears in every log line the request produces, and is repeated as `correlationId` in every error the API itself produces, so that it can be quoted in a bug report. Work the request hands to a background thread, including the notification listeners, keeps the same id. An inbound id is only believed if it is at most 64 characters of letters, digits, dashes and underscores, since the value goes into log lines and back out in a header.
- Local development infrastructure with docker compose: PostgreSQL 17 with pgvector and Mailpit for catching emails.
- `.env.example` documenting every backend and AI service setting.
- Development guide in `docs/DEVELOPMENT.md`.
- Spring Boot 4.0 backend in `backend/` (Java 21, Maven wrapper): `dev`, `test` and `prod` profiles, Flyway baseline migration (pgvector extension and `ai` schema), health and info endpoints, OpenAPI docs with Swagger UI.
- Consistent JSON error responses (RFC 9457 problem details with a `code` and, for validation failures, a list of field errors).
- Backend integration tests against a real PostgreSQL with Testcontainers, plus a JaCoCo coverage report.
- GitHub Actions CI: the backend build and tests run on every pull request and on `main`, with path filters and a single `ci-ok` status check. The README shows a CI badge.
- Branch protection on `main`: changes only through pull requests with a green `ci-ok` check; force-pushes and branch deletion are blocked.
- Weekly Dependabot updates for Maven dependencies and GitHub Actions.
- Users table with roles (customer, agent, admin), emails stored trimmed and lowercase, and constraints enforced by the database.
- Passwords are hashed with BCrypt (strength 12) and must have 8 to 72 characters with at least one letter and one digit.
- The first admin account is created on startup from `ADMIN_EMAIL` / `ADMIN_PASSWORD` when no active admin exists.
- Sign-up, login and current-user endpoints (`POST /api/v1/auth/register`, `POST /api/v1/auth/login`, `GET /api/v1/auth/me`) with 15-minute JWT access tokens (HS256).
- Every endpoint except sign-up, login, health, info and the API docs requires a bearer token; authentication and permission failures return problem details with codes `UNAUTHORIZED` / `FORBIDDEN`.
- Login is limited to 5 attempts per minute per client address and email (`429` with `Retry-After`).
- Swagger UI has an "Authorize" button for bearer tokens.
- API guide in `docs/API.md` with the authentication flow, examples and error codes.
- Refresh tokens: sign-up and login also set an HttpOnly, `SameSite=Strict` cookie that `POST /api/v1/auth/refresh` swaps for a new access token. Each refresh token works once and is replaced (rotation); reusing an old one ends the whole session. Sessions last 7 days from the last refresh (`JWT_REFRESH_TTL`).
- `POST /api/v1/auth/logout` ends the session and clears the cookie, also with an expired access token.
- Refresh and logout require the header `X-Requested-With: helpdesk`.
- A daily job deletes refresh tokens that expired more than a day ago.
- User administration for admins: `GET /api/v1/users` (filter by role, active flag and a search text over email and name; paged and sortable), `GET /api/v1/users/{id}`, `POST /api/v1/users` (create a customer, agent or admin) and `PATCH /api/v1/users/{id}` (name, role, active flag). Other roles get `403`.
- The last active admin can't be demoted or deactivated, also when two admins act at the same moment, and admins can't demote or deactivate themselves (`409 CONFLICT`).
- Deactivating a user or changing their role ends all their sessions at once; reactivated users sign in again with their password.
- `POST /api/v1/auth/change-password` lets any signed-in user change their password. Their other sessions end; the current one stays signed in. It shares the login rate limit.
- List endpoints return a common page format (`content`, `page`, `size`, `totalElements`, `totalPages`), cap the page size at 100 and reject unknown sort fields with `400`.
- Ticket categories (`/api/v1/categories`): six seeded categories (General, Billing / Fees, Technical, Academics, Facilities, Account) with descriptions. Every signed-in user reads the active ones; admins create, rename, describe, deactivate and delete them and can list inactive ones with `?all=true`. Names are unique ignoring case.
- SLA policies (`/api/v1/sla-policies`): first-response and resolution targets in minutes for each priority (LOW, MEDIUM, HIGH, URGENT), seeded with 1440/7200, 480/4320, 120/1440 and 30/240. Everyone signed in reads them; admins change them (1 minute to 60 days, first response before resolution).
- Admin settings (`/api/v1/settings`): `ai.auto_apply_classification` (default `false`), `ticket.auto_close_days` (default `3`, 1-30) and `ticket.reopen_window_days` (default `7`, 1-30), validated by type and range; each change records when and by whom.
- The database enforces the new rules too: trimmed, case-insensitively unique category names, valid SLA minutes and only known setting keys.
- Category, SLA and settings changes are refused (`403`) for an admin whose admin access ended after their token was issued, and every admin change is logged.
- Tickets (`/api/v1/tickets`): customers raise tickets and see only their own; agents and admins see all of them and create tickets for a customer, with a priority. Someone else's ticket looks like a missing one (`404`). Lists are paged and sort by creation or update time, priority, status or number.
- Every ticket gets a number like `HD-1001` and first-response and resolution deadlines from the SLA policy of its priority.
- The ticket list filters by status, priority, category, assignee, unassigned, customer, missed deadlines and creation time, and can also be sorted by deadline. Filters combine; the ones about customers, assignees and deadlines are for agents and admins.
- Text search over ticket numbers, titles and descriptions (`q`), ignoring case and also inside words, backed by trigram indexes (PostgreSQL extension `pg_trgm`).
- Status workflow (`POST /api/v1/tickets/{id}/status`): agents start, pause, resolve and reopen tickets; customers cancel, confirm and, within `ticket.reopen_window_days`, reopen their own. Any other move is a `409 INVALID_STATUS_TRANSITION` that says what is allowed.
- Assignment (`POST /api/v1/tickets/{id}/assign`): agents take free tickets and give back their own, admins assign any active agent or admin. Starting work on a free ticket assigns it too.
- `PATCH /api/v1/tickets/{id}`: customers edit title and description while the ticket is open; agents and admins change priority and category until it is closed. A new priority sets new deadlines.
- Escalation (`POST /api/v1/tickets/{id}/escalate`): once per ticket, the customer raises the priority by one level and says why. Tickets show `escalatedAt` and `escalationReason`.
- Comments (`/api/v1/tickets/{id}/comments`): customers and the team exchange public messages; agents and admins also write internal notes that customers never see. The first public answer from the team counts as the first response, and a customer's answer moves a waiting ticket back to `IN_PROGRESS`. Closed tickets take no comments.
- A status change can carry a `note`, which is saved as a comment, public or internal.
- Tickets show a `commentCount`, which leaves out internal comments for customers.
- Ticket history (`GET /api/v1/tickets/{id}/events`): every change of a ticket is recorded with who, when, and the old and new value, in the same transaction as the change. Agents and admins can read it.
- Missed SLA deadlines are found every minute, marked on the ticket and escalated by one priority level. A late answer between two checks counts too.
- Resolved tickets close themselves after `ticket.auto_close_days`, with a comment that says why. If the customer replied after the solution, the ticket waits for an answer of the team first.
- The first status change by an agent or admin is recorded as the first response.
- Nobody overwrites someone else's change: ticket updates carry the `version` they are based on, and the second of two simultaneous changes gets a `409 CONFLICT`.
- Notifications: customers and the team are told what happened to their tickets, never about their own actions. `GET /api/v1/notifications` (paged, `unread=true`), `GET /api/v1/notifications/unread-count`, `POST /api/v1/notifications/{id}/read` and `POST /api/v1/notifications/read-all`.
- Emails for the notifications that need attention, as plain text and HTML with a link to the ticket. Switched by `MAIL_ENABLED`; a mail server that is down never affects the action itself.
- Reports for agents and admins. `GET /api/v1/reports/summary` shows what came in and what was finished, tickets by status, priority and category, average and median response and resolution times, how often deadlines were missed, escalations and the work of every agent. `GET /api/v1/reports/trend` shows created and resolved tickets and the backlog for each day or week.
- Demo data: the `demo` profile fills an empty database with a fictional coaching institute (19 people, 84 tickets with comments and history, spread over the last 60 days). Restarting adds nothing, and a database that already has tickets is left alone. The passwords come from `DEMO_ADMIN_PASSWORD`, `DEMO_AGENT_PASSWORD` and `DEMO_CUSTOMER_PASSWORD`; only the `dev` profile has defaults.
- Eight sample policy documents of the same institute in `samples/kb/`, for the knowledge base.
- Swagger UI: groups in a useful order, examples for requests, answers and errors, and login examples that work with the demo data.
- `docs/ARCHITECTURE.md` with diagrams of the system, a request and the data model, and a walkthrough in `docs/API.md`.
- The database refuses a ticket that was answered, resolved or closed before it was created.

- The backend runs as a container: `backend/Dockerfile` builds it in two stages and ships it on a pinned Java 21 runtime, as a user that is not root, with a health check on `/actuator/health`. The application is split into four image layers, so a code change rewrites less than half a megabyte.
- `docker compose --profile full up --build` starts the database, the mail server and the backend container together, with or without demo data. Plain `docker compose up -d` is unchanged and still starts only the database and the mail server.
- The backend refuses to start when a required setting is missing and names all of them at once (`JWT_SECRET` always, `DB_URL`, `DB_USERNAME` and `DB_PASSWORD` in the `prod` profile), as a short note instead of a stack trace. No value is ever logged.
- `prod` profile settings for a container: a small, configurable connection pool (`DB_POOL_SIZE`), no SQL and no colour codes in the log, and logs to standard output only.
- A mail provider that needs a login can be configured with `MAIL_USERNAME`, `MAIL_PASSWORD`, `MAIL_AUTH` and `MAIL_STARTTLS`.
- `docs/DEPLOYMENT.md`: the container image, every environment variable with which are required and which are secret, a first deployment step by step, a smoke test and how to upgrade.
- CI builds the container image on every backend change, publishes nothing, and fails if the image would run as root.
- `render.yaml` at the repository root: the whole web service as code, built from `backend/Dockerfile`, with a health check that keeps the previous version live if a new one does not answer, auto-deploy from `main`, and every setting listed - values inline where they are the same everywhere, and marked to be typed into the dashboard where they are secret.
- `scripts/reset-demo-data.sql` empties the public demo in one transaction so the next start fills it again. There is no endpoint for it on purpose: only someone who can sign in to the database can run it.
- The server listens on the port a hosting platform asks for (`PORT`), and still on 8080 locally. `SERVER_PORT` keeps working and overrides it.

### Changed
- `docs/DEPLOYMENT.md` is now a step-by-step guide in the order the work happens - the database, the web service, the first deploy, a smoke test and living with it - instead of a reference for the container image. It names every screen and button, the nine settings to type, two tested PowerShell commands for generating the signing key and the passwords, the three most likely first-deploy failures with their fix, and what the free plans mean in plain words.
- Emails are switched off on a deployment by decision rather than by default: free hosting plans block the SMTP ports, so an attempt hangs instead of failing. Notifications inside the app are unaffected, and the two ways to switch email on later are documented.
- The `prod` connection pool suits a hosted database that suspends itself: it keeps no connection open while nothing is happening, so nothing goes stale and nothing keeps the database awake, and its waits are long enough for a database that has to start up before it can answer. The first request after a quiet spell is slow and succeeds.
- The container image stops the JIT compiler at its quick tier (`-XX:TieredStopAtLevel=1`). On the tenth of a CPU a free hosting plan gives, the optimising compiler's threads compete with the startup they are meant to speed up: five starts without the flag took 375 to 545 seconds to report healthy and five with it took 198 to 247, and it uses about 35 MB less memory. The trade-off is a lower ceiling on sustained throughput, which a single small instance never reaches.
- Stopping the backend is now written down as a graceful shutdown with a 25-second limit, and the container is given 40 seconds before Docker would kill it, so the last emails of a request still go out.
- In the OpenAPI document, comments have the tag `Comments` and the history of a ticket belongs to `Tickets`. Errors are described with their `code` and `errors`, and optional filters are no longer filled in when you try a request.
- JSON numbers and booleans must be real ones: text such as `"3"`, `"true"` or `""` in their place is a `400` instead of being converted or read as `null`.
- A badly encoded query string (for example `?q=100%`) now returns `400 VALIDATION_FAILED` instead of `500`.
- A number sent for a named value in a JSON body (for example `"role": 1`) is now refused with `400` instead of being read as a position in the list.
- Deleting a category that tickets refer to now deactivates it instead, so those tickets keep their category.
- A JSON value of the wrong type (for example an unknown role, or text where a number belongs) and a path or query value that can't be converted now return `400 VALIDATION_FAILED` with the field name and what it accepts, instead of a general message. The rejected value is never repeated in the answer.
- A decimal number sent for a whole-number field (for example `90.9` minutes) is now refused with `400` instead of being cut to `90`, and a number too large for its field is reported as out of range on that field.
- User objects in API responses (`/auth/me`, sign-up, login, refresh) now also include `active`, `createdAt` and `lastLoginAt`.
- Times are kept at microsecond precision, the same as the database, so a time in a response always equals the stored value.
- The PostgreSQL image is pinned to `pgvector/pgvector:0.8.7-pg17` instead of the moving `pg17` tag.
- The backend runs on Spring Boot 4.2 (4.2.0, up from 4.0.10) with springdoc-openapi 3.2.1 (up from 3.0.3). No change in API behaviour.
- Dependabot no longer proposes new Spring Boot minor or major lines; those upgrades are planned by hand. Patch releases still arrive automatically.
- `.env.example` leaves `ADMIN_PASSWORD` empty, so no shared default admin password exists.
- The backend now requires `JWT_SECRET` (base64, at least 256 bits) in every profile and refuses to start without it. `.env.example` leaves it empty and shows how to generate one.
- The login rate limit identifies a visitor by the address the CDN in front of the hosted demo reports, instead of by whatever address the connection arrives from. On that platform the proxy connects from a pool, so every failed login used to open a counting window of its own and twenty in a row produced no `429` at all. The production profile now asks Tomcat for `CF-Connecting-IP`, which the CDN sets itself and refuses to accept from a client, so each visitor gets their own allowance and an `X-Forwarded-For` a client writes is not read at all. No proxy address is trusted to say who the client is: the list of peers allowed to speak for a client is written out as the two loopback addresses, rather than left at Tomcat's default of nine ranges - the production profile is also what the published image and `docker compose --profile full` run, where there is no CDN in front and a trusted peer would mean any client could name its own address. The limit is unchanged for a visitor arriving over IPv6, who controls enough addresses to get a fresh allowance whenever they want one.

### Fixed

- A request that needs a row another request is in the middle of changing no longer waits indefinitely. Connections now set a ten-second `lock_timeout`, and giving up on the wait is answered `409` with "Someone else is changing this right now. Please try again in a moment." Previously the request waited up to five minutes for the socket timeout and then answered a generic `500`, which gave the caller no way to tell a busy row from a broken server.

- Errors raised outside the API's own handlers are now answered like the rest of the API. The `/error` path used to answer `{"timestamp":"...","status":999,"error":"None"}` as plain JSON, with no error code and a status that is not a status; it now answers an RFC 9457 problem detail with the real status, a `code` and the correlation id, built from the status alone so that no message, exception or stack trace can leak through it. An unknown path under the API no longer answers "No static resource api/v1/nope.", which named internal machinery and echoed the path back, but simply says there is nothing at that path.

### Security

- Every response now carries a content security policy and `Referrer-Policy: no-referrer`. The policy keeps scripts, styles, images, fonts and connections to this origin, closes `object-src` and `base-uri`, and refuses framing through `frame-ancestors` as well as the `X-Frame-Options: DENY` that was already there. Two things are allowed beyond this origin and no more: inline styles, and `data:` images, which Swagger UI's stylesheet uses for its copy, checkbox and model-toggle controls. Its scripts needed no relaxing at all. Tests assert all four headers on real responses, including on the Swagger UI page itself.
- The set of Actuator endpoints reachable over HTTP is pinned by a test that reads what Actuator reports rather than what the configuration says, so an endpoint added by a dependency fails the build as surely as one added by hand. It is still `health` and `info` only, with no component details, and an anonymous caller gets the status and the names of the two availability probes and nothing else.
- The demo accounts cannot change their password. Their passwords are published next to the live address so that anybody can look around without signing up, which also meant any visitor could change one and lock every other visitor out until the data was reset. The attempt is now refused with `403 FORBIDDEN` and a message that points at signing up for an account of your own, which can change its password as before. Only the accounts the `demo` profile seeds are affected; a normal installation shares nothing.
