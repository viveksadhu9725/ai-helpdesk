# Development guide

This guide shows how to run the project on Windows: the local infrastructure (the PostgreSQL database and Mailpit, a fake mail server that catches every email the app sends), the Spring Boot backend, either with the Maven wrapper or as a container, and the Python AI service. The frontend is added in a later step; its instructions will be added here when it exists.

All commands are for **PowerShell**, run from the repository root (the folder that contains `docker-compose.yml`) unless a step says otherwise.

## What runs where

| Service | What it is | Port | URL / address |
|---|---|---|---|
| `postgres` | PostgreSQL 17 with the pgvector extension | 5432 | `localhost:5432`, database `helpdesk` |
| `mailpit` (SMTP) | Receives emails sent by the backend | 1025 | `localhost:1025` |
| `mailpit` (web UI) | Shows the caught emails in a browser | 8025 | http://localhost:8025 |
| Backend (Spring Boot) | The REST API. Run it with the Maven wrapper while you work on it, or [as a container](#the-whole-stack-in-docker) | 8080 | http://localhost:8080 |
| AI service (FastAPI) | Classification, retrieval and the customer assistant. [Run it with uv](#run-the-ai-service) or as a container | 8000 | http://localhost:8000/docs |

Later services and their ports:

| Service | Port | URL |
|---|---|---|
| Frontend | 5173 | http://localhost:5173 |

## Prerequisites

1. **Git**: https://git-scm.com/download/win
2. **Java 21** (for the backend), for example Eclipse Temurin 21: https://adoptium.net/temurin/releases/?version=21
   Maven itself is not needed: the backend comes with the Maven wrapper (`mvnw`), which downloads the right Maven version on first use.
3. **uv** (for the AI service), which installs Python itself as well: https://docs.astral.sh/uv/getting-started/installation/

   ```powershell
   winget install --id=astral-sh.uv -e
   ```

   Python does not have to be installed separately: `uv` reads `ai-service/.python-version` and fetches the right version on first use.
4. **Docker Desktop** with the WSL 2 backend: https://docs.docker.com/desktop/setup/install/windows-install/
   After installing, start Docker Desktop and wait until it says *Engine running*.
5. Check that everything works:

   ```powershell
   git --version
   java -version
   uv --version
   docker --version
   docker compose version
   ```

   `docker compose` (with a space) is Compose v2. The old `docker-compose` command is not needed.

## First-time setup

1. Clone the repository and go into it:

   ```powershell
   git clone https://github.com/viveksadhu9725/ai-helpdesk.git
   cd ai-helpdesk
   ```

2. Create your own `.env` from the example:

   ```powershell
   Copy-Item .env.example .env
   ```

   `.env` holds your local settings and secrets. Git ignores it, so it never gets committed. The defaults in `.env.example` are enough to start the database and Mailpit. Before the first backend start, generate a `JWT_SECRET` (see [JWT secret](#jwt-secret)): the backend refuses to start without one. Set `ADMIN_PASSWORD` to get an admin account on the first backend start (see [First admin account](#first-admin-account)). Fill in the other secret values (`AI_INTERNAL_TOKEN`, `GEMINI_API_KEY`, …) when the backend and AI service need them. The comments in the file explain each one.

   The infrastructure also starts **without** a `.env` file, because `docker-compose.yml` has the same safe defaults built in.

## Everyday commands

| I want to… | Command |
|---|---|
| Start the database and the mail server (in the background) | `docker compose up -d` |
| Start those **and the backend container** | `docker compose --profile full up --build -d` |
| See what is running and whether it is healthy | `docker compose ps` |
| Follow the logs of all services (Ctrl+C to stop following) | `docker compose logs -f` |
| See the logs of one service | `docker compose logs -f postgres` |
| Stop everything (**data is kept**) | `docker compose down` |
| Restart one service | `docker compose restart postgres` |

`docker compose up -d` starts the database and the mail server only. The backend container is in the `full` profile, so it is left out unless you ask for it; that is what the second line above does, and it is explained under [The whole stack in Docker](#the-whole-stack-in-docker).

After `docker compose up -d`, wait a few seconds and run `docker compose ps`. Both services should show `(healthy)` in the `STATUS` column:

```
NAME                 IMAGE                     STATUS
helpdesk-mailpit-1   axllent/mailpit:v1.34.0   Up 10 seconds (healthy)
helpdesk-postgres-1  pgvector/pgvector:0.8.7-pg17  Up 10 seconds (healthy)
```

If it says `(health: starting)`, wait a little and check again.

## Using the database

Open a `psql` shell **inside** the container. You don't need to install PostgreSQL on Windows:

```powershell
docker compose exec postgres psql -U helpdesk -d helpdesk
```

Useful commands inside `psql`:

| Command | What it does |
|---|---|
| `\dt` | list tables |
| `\dn` | list schemas |
| `\dx` | list installed extensions |
| `\q` | quit |

Run a single query without opening the shell:

```powershell
docker compose exec postgres psql -U helpdesk -d helpdesk -c "SELECT version();"
```

To check that pgvector works:

```powershell
docker compose exec postgres psql -U helpdesk -d helpdesk -c "CREATE EXTENSION IF NOT EXISTS vector;"
docker compose exec postgres psql -U helpdesk -d helpdesk -c "SELECT '[1,2,3]'::vector <=> '[1,2,4]'::vector AS cosine_distance;"
```

The second query prints a small number (about `0.0085`). That is the cosine distance between the two vectors. The app uses this operator later to find similar tickets and knowledge-base passages.

To connect from a desktop tool (DBeaver, IntelliJ, pgAdmin), use host `localhost`, port `5432`, database `helpdesk`, user `helpdesk`, password `helpdesk`, or the values you set in `.env`.

## Reading emails in Mailpit

Open http://localhost:8025 in your browser. Every email the backend sends locally lands here instead of reaching a real inbox, so testing never emails real people.

With the `dev` profile emails are on. To see one, create a ticket as a customer and answer it as an agent: a few moments later the customer's email is in Mailpit. [`API.md`](API.md#who-is-told-what) lists what is emailed to whom. Mailpit keeps emails only until its container stops.

| Variable | Meaning | Default |
|---|---|---|
| `MAIL_ENABLED` | `false` sends nothing. Notifications in the app still work. | `true` with `dev`, otherwise `false` |
| `MAIL_HOST`, `MAIL_PORT` | The mail server | `localhost`, `1025` (Mailpit) |
| `MAIL_FROM` | The sender | `helpdesk@localhost` |
| `APP_BASE_URL` | The web app. Emails link to it. | `http://localhost:5173` |

At startup the log says whether emails are on or off. If Mailpit is not running, the app works as usual and logs `Could not send ...` for each email. Tests never send emails.

In production there are no defaults for `MAIL_HOST`, `MAIL_FROM` and `APP_BASE_URL`: with `MAIL_ENABLED=true` the app doesn't start without them. Set `MAIL_PORT` too. A real mail server usually also needs Spring's own settings, as environment variables:

- `SPRING_MAIL_USERNAME` and `SPRING_MAIL_PASSWORD`
- `SPRING_APPLICATION_JSON={"spring.mail.properties":{"mail.smtp.auth":"true","mail.smtp.starttls.enable":"true","mail.smtp.starttls.required":"true"}}`

## Resetting the database

> ⚠️ **Warning: this deletes all local data** (every table, ticket and user in your local database). It cannot be undone. It only affects your local Docker volume, never a deployed database.

```powershell
docker compose down -v
docker compose up -d
```

`-v` also removes the named volume `helpdesk_pgdata`, where PostgreSQL keeps its files. On the next `up`, PostgreSQL starts with a fresh, empty database. Once the backend exists, it recreates the tables on startup (Flyway migrations).

Plain `docker compose down` (without `-v`) **keeps** your data.

Reset when the local data is in a bad state, or after you change `DB_NAME`, `DB_USERNAME` or `DB_PASSWORD` in `.env`. PostgreSQL reads those values only the first time it creates the database. Later changes are ignored until the volume is deleted.

## Run the backend

The backend is a Spring Boot 4 application in `backend/`. It needs the database, so start the infrastructure first.

```powershell
docker compose up -d --wait
cd backend
.\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=dev"
```

The first run downloads Maven and all dependencies, which takes a few minutes. The app is ready when the log says `Started HelpdeskApplication`. Stop it with **Ctrl+C**. The app shuts down cleanly (`Graceful shutdown complete`); after that, Windows may ask `Terminate batch job (Y/N)?` because `mvnw.cmd` is a batch file. Answer `Y`.

On startup, Flyway applies any new database migrations from `backend/src/main/resources/db/migration/`. The log shows lines like `Successfully applied 1 migration to schema "public"`.

### Useful URLs

| URL | What it shows |
|---|---|
| http://localhost:8080/actuator/health | `{"status":"UP"}` when the app and its database are fine |
| http://localhost:8080/actuator/info | the app name and version |
| http://localhost:8080/swagger-ui.html | Swagger UI: browse and try the API in the browser |
| http://localhost:8080/v3/api-docs | the OpenAPI description as JSON |

Only `health` and `info` are exposed under `/actuator`. Other actuator endpoints (`env`, `beans`, ...) are not available: without a token they answer `401` like every protected path, and with a token `404`, because they can reveal configuration.

### Profiles

A profile is a named set of settings. The shared settings are in `application.yml`; each profile file overrides some of them.

| Profile | File | Used for |
|---|---|---|
| `dev` | `application-dev.yml` | local development: reads the repository `.env`, more detailed logging for the app's own code, refresh cookie without `Secure` (plain http) |
| `test` | `src/test/resources/application-test.yml` | automated tests (switched on by the tests themselves) |
| `prod` | `application-prod.yml` | the deployed app and the backend container: connection pool, no SQL in the log, logs to standard output |
| `demo` | none, used together with another one | fills an empty database with [demo data](#demo-data): `dev,demo` locally, `prod,demo` for a public demo |

Choose the profile with `-Dspring-boot.run.profiles=dev` (Maven) or the `SPRING_PROFILES_ACTIVE` environment variable.

### Where the settings come from

The database connection is read from `DB_URL`, `DB_USERNAME` and `DB_PASSWORD`. In order of priority:

1. **Real environment variables** (for example set in the PowerShell session or by the hosting platform).
2. **The repository `.env` file**, with the `dev` profile only. `application-dev.yml` imports `../.env` (relative to `backend/`) if the file exists. Lines like `DB_URL=...` are plain `key=value` pairs, so Spring reads the file as a `.properties` file.
3. **Defaults in `application-dev.yml`** (and in the test profile), which match `docker-compose.yml` (`localhost:5432`, database, user and password `helpdesk`). That is why the backend starts even without a `.env`.

`application.yml`, which every profile shares, deliberately has **no** default for the database. A default pointing at `localhost` is wrong on every server, so it lives in the development profile instead of being inherited by whatever profile a server happens to be started with. Any start that is not `dev` or `test` therefore has to provide `DB_URL`, `DB_USERNAME` and `DB_PASSWORD`, and refuses to start when one is missing:

```
Description:

A required setting is missing.
    DB_PASSWORD: the password of that user
```

That also covers the case worth catching: a server started with `SPRING_PROFILES_ACTIVE=production` (or an empty value) does not load `application-prod.yml` at all, and would otherwise have quietly connected to `localhost`.

### JWT secret

Access tokens are signed with `JWT_SECRET`: base64 of at least 32 random bytes (256 bits). There is no default, in any profile. If it is missing, not base64 or too short, the backend **refuses to start** and the error says what is wrong (it never prints the value).

Generate one and paste it into `.env` after `JWT_SECRET=`:

```powershell
$b = New-Object byte[] 64; [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b); [Convert]::ToBase64String($b)
```

With bash: `openssl rand -base64 64 | tr -d '\r\n'`. Keep it secret: anyone who has it can create valid tokens for any user. Changing it signs everyone out, because existing tokens stop being accepted. `JWT_ACCESS_TTL` (default `15m`) sets how long a token is valid. Tests use their own fixed test-only key from `application-test.yml`.

### First admin account

Nobody can sign up as an admin, so the backend creates the first one itself, from two settings:

```properties
ADMIN_EMAIL=admin@example.com
ADMIN_PASSWORD=<choose one: 8-72 characters, at least one letter and one digit>
```

Put them in your `.env` (or set them as environment variables) **before** starting the backend. `.env.example` ships with an empty `ADMIN_PASSWORD` on purpose, so nobody runs with a password copied from the repository.

What happens on every startup:

| Situation | What the backend does |
|---|---|
| An active admin already exists | Nothing. The two settings are only used for the very first admin, so changing `ADMIN_PASSWORD` later has **no effect** on an existing admin. |
| No active admin, both settings set and valid | Creates an active `ADMIN` named "Administrator" with the email trimmed and lowercased, and logs `Created initial admin admin@example.com`. Only the BCrypt hash of the password is stored; the password itself is never logged. |
| No active admin, a setting is missing | Logs one `WARN` line explaining how to set them, and starts normally without an admin. |
| No active admin, password breaks the rules | **Refuses to start** and says which rule was broken. A weak admin password is never accepted quietly. |
| No active admin, but the email belongs to an existing account that is not an active admin (a customer, an agent or a deactivated admin) | Logs a `WARN` and leaves that account alone. An existing account is never turned into an admin or reactivated automatically; pick another `ADMIN_EMAIL`, or delete that account (see below). |
| `ADMIN_EMAIL` is not a valid email address | Refuses to start with a message naming `helpdesk.admin.email`. |

To check the admin in the database:

```powershell
docker compose exec postgres psql -U helpdesk -d helpdesk -c "SELECT id, email, role, active, created_at FROM users WHERE role = 'ADMIN'"
```

**Resetting the admin** (for example if you forgot the local password): delete the local admin, set the new values in `.env`, and restart the backend. It then creates the admin again.

```powershell
docker compose exec postgres psql -U helpdesk -d helpdesk -c "DELETE FROM users WHERE role = 'ADMIN'"
```

Resetting the whole database (see [Resetting the database](#resetting-the-database)) has the same effect, but also deletes everything else.

### Demo data

The `demo` profile fills an empty database with two months in the life of the fictional Northbridge Coaching Institute: 1 admin, 3 agents, 15 customers and 84 tickets with comments, internal notes and history. The times count back from the first start, so the lists and reports look current.

```powershell
docker compose down -v      # deletes all local data, see "Resetting the database"
docker compose up -d --wait
cd backend
.\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=dev,demo"
```

| Role | Email | Password |
|---|---|---|
| Customer | `aarav.mehta@northbridge.example`, `sneha.patil@...`, `vikram.chauhan@...` and 12 more | `customer-2026` |
| Agent | `kavita.iyer@northbridge.example`, `imran.qureshi@...`, `sandeep.kulkarni@...` | `agent-2026` |
| Admin | `meenakshi.raghavan@northbridge.example` | `DEMO_ADMIN_PASSWORD`, see `.env.example` |

The agent's and customer's passwords above are the same two the hosted demo publishes, and that is
deliberate. **`backend/src/main/resources/openapi/examples.json` is written once and served by every
Swagger UI there is** — the one on your own machine and the one on the public address — so it cannot
hold a value that is right in one place and wrong in another. It held `Demo-customer-2026` once,
which was the local default while the hosted service used something else, and a visitor pressing
**Execute** on `POST /api/v1/auth/login` got a `401` on the first thing the README asked them to do.
Three files now have to agree and two tests say so: `openapi/examples.json`, the defaults in
`application-dev.yml`, and the commented-out ones in `.env.example`. Change one and the build tells
you which of the others you forgot. The admin's password is not in that set — it is a real secret
([DECISIONS D64](DECISIONS.md)) and only the dev profile has a default for it.

What happens on every start with the `demo` profile:

| Situation | What the backend does |
|---|---|
| A demo account exists | Nothing: `Demo data is already there`. Restarting never creates anything twice. |
| There are tickets, but no demo accounts | Nothing, and a `WARN`. A database that somebody works with is left alone. |
| A password is missing, too weak or used twice | **Refuses to start** and says which one. With `dev` there are defaults; with `prod,demo` you set all three, and the default of the admin is refused. |
| Otherwise | Creates everything in one transaction, in about a second, without notifications or emails. |

Good to know:

- Set `ADMIN_EMAIL` and `ADMIN_PASSWORD` before the first start. Your own admin is created first. Afterwards the demo admin counts as an active admin, so no other one is created.
- The data gets older. After a few days without a reset, open tickets have missed their deadlines and resolved ones have closed themselves, as in real life. Reset the database to start again.
- People and tickets are in `backend/src/main/resources/demo/`. `DemoTicketsTest` checks every change there.

### Run the tests

```powershell
cd backend
.\mvnw.cmd -B verify
```

`verify` compiles the code, runs all tests and builds the jar. **Docker Desktop must be running**: the integration tests start their own throw-away PostgreSQL (the same `pgvector/pgvector:0.8.7-pg17` image as compose) with Testcontainers. They never touch your local `helpdesk` database, and the container is removed after the run.

The code coverage report (JaCoCo) is written to `backend/target/site/jacoco/index.html`. Open it in a browser to see which lines the tests run.

To run one test class only:

```powershell
.\mvnw.cmd test "-Dtest=GlobalExceptionHandlerTest"
```

### Error responses

Every error from the API has the same JSON shape, based on the RFC 9457 "problem details" standard, plus a `code` that clients can check:

```json
{
  "status": 400,
  "title": "Bad Request",
  "detail": "Request validation failed.",
  "instance": "/api/v1/tickets",
  "code": "VALIDATION_FAILED",
  "errors": [{ "field": "title", "message": "must not be blank" }]
}
```

`errors` only appears for validation failures. Unexpected server errors return `500` with code `INTERNAL_ERROR` and a generic message; the details go to the server log only. The full list of codes is in [`docs/API.md`](API.md#errors).

### Getting an access token

Everything except sign-up, login, health, info and the API docs needs an access token (details in [`docs/API.md`](API.md#authentication)). Tokens are valid for 15 minutes.

**In Swagger UI** (http://localhost:8080/swagger-ui.html):

1. Open `POST /api/v1/auth/login` (or `register`), click **Try it out**, fill in the body and click **Execute**.
2. Copy the `accessToken` value from the response (without the quotes).
3. Click **Authorize** at the top of the page, paste the token (without the word `Bearer`) and click **Authorize**, then **Close**.
4. Every request you try now sends `Authorization: Bearer <token>`. Try `GET /api/v1/auth/me`. The padlock icons show which operations need the token.

**With PowerShell:**

```powershell
$body = @{ email = "admin@example.com"; password = "<your ADMIN_PASSWORD>" } | ConvertTo-Json
$login = Invoke-RestMethod -Method Post -Uri http://localhost:8080/api/v1/auth/login -ContentType "application/json" -Body $body
Invoke-RestMethod -Uri http://localhost:8080/api/v1/auth/me -Headers @{ Authorization = "Bearer $($login.accessToken)" }
```

**With curl** (Git Bash):

```bash
TOKEN=$(curl -s -X POST http://localhost:8080/api/v1/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"email":"asha@example.com","password":"Secret-pass-2026"}' | sed -E 's/.*"accessToken":"([^"]+)".*/\1/')
curl -s http://localhost:8080/api/v1/auth/me -H "Authorization: Bearer $TOKEN"
```

Create a customer to play with through `POST /api/v1/auth/register`. Login allows 5 attempts per minute for each client address and email; after that it answers `429` with a `Retry-After` header.

### Trying refresh and logout

Login and sign-up also set the refresh-token cookie `helpdesk_refresh` (details in [`docs/API.md`](API.md#post-apiv1authrefresh)). In the `dev` profile the cookie is sent without `Secure`, so it works over plain `http://localhost`.

**In Swagger UI** the browser keeps the cookie for you: log in, then try `POST /api/v1/auth/refresh` and `POST /api/v1/auth/logout` and type `helpdesk` into the `X-Requested-With` field.

**With curl** (Git Bash), a cookie jar plays the browser. `-c` saves cookies from the response, `-b` sends them:

```bash
JAR=$(mktemp)
API=http://localhost:8080/api/v1/auth

# Log in: the jar now holds helpdesk_refresh.
curl -s -c "$JAR" -X POST $API/login -H 'Content-Type: application/json' \
  -d '{"email":"asha@example.com","password":"Secret-pass-2026"}'

# New access token; the jar gets the rotated refresh token.
curl -s -i -b "$JAR" -c "$JAR" -X POST $API/refresh -H 'X-Requested-With: helpdesk'

# Without the header: 403 FORBIDDEN.
curl -s -i -b "$JAR" -X POST $API/refresh

# Log out: 204, and the Set-Cookie with Max-Age=0 empties the jar.
curl -s -i -b "$JAR" -c "$JAR" -X POST $API/logout -H 'X-Requested-With: helpdesk'

# The session is over: 401 "Session expired, please sign in again".
curl -s -i -b "$JAR" -X POST $API/refresh -H 'X-Requested-With: helpdesk'
```

To see reuse detection, copy the cookie value from the jar before a refresh, wait more than 10 seconds after that refresh, and send the old value again with `-H "Cookie: helpdesk_refresh=<old value>"`: the answer is `401`, and the newest cookie in the jar stops working too.

The tokens are in the `refresh_tokens` table, as SHA-256 hashes only:

```powershell
docker compose exec postgres psql -U helpdesk -d helpdesk -c "select id, user_id, family_id, revoke_reason, replaced_by_id, expires_at from refresh_tokens order by id desc limit 10;"
```

A daily job (03:30 UTC) deletes tokens that expired more than a day ago and logs how many it removed.

### Scheduled jobs

| Job | Default (UTC) | Setting | What it does |
|---|---|---|---|
| SLA breach job | every minute | `helpdesk.jobs.sla-breach-cron` | Marks missed deadlines and raises the priority |
| Auto-close job | every hour at :10 | `helpdesk.jobs.auto-close-cron` | Closes tickets that have been resolved for `ticket.auto_close_days` |
| Token cleanup | daily at 03:30 | `helpdesk.refresh-token.cleanup-cron` | Deletes expired refresh tokens |

The rules are in [`docs/API.md`](API.md#deadlines-and-automatic-changes). The values are Spring cron expressions with six fields, seconds first. `"-"` turns a job off, as the test profile does for all of them.

The jobs run on threads named `job-1`, `job-2` and so on. The two ticket jobs end each run with one summary line:

```
[job-1] TicketBatch : SLA breach job: checked 3, breached 3, escalated 2, busy 0, failed 0, 48 ms
```

`busy` are tickets somebody was changing at that moment, and `failed` are tickets with an error. Both are logged above with their id, and the next run tries them again. A run that finds nothing logs its line at `DEBUG`, which the `dev` profile shows. `helpdesk.jobs.page-size` (100) is how many ticket ids a job loads at once.

**Trying them locally.** Start the backend with shorter schedules:

```powershell
cd backend
.\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=dev" "-Dspring-boot.run.arguments='--helpdesk.jobs.sla-breach-cron=*/5 * * * * *' '--helpdesk.jobs.auto-close-cron=*/5 * * * * *'"
```

1. As admin, set a short policy: `PUT /api/v1/sla-policies/MEDIUM` with `{ "firstResponseMinutes": 1, "resolutionMinutes": 2 }`.
2. Create a ticket, wait a minute and look at its events. Put the policy back to 480 / 4320 afterwards.
3. `ticket.auto_close_days` is at least 1 day, so make a resolved ticket older in the database. Move all its times, and those of its comments: the database refuses a ticket that was answered, resolved or closed before it was created, and the job leaves a ticket alone when the customer wrote after the solution.

   ```powershell
   docker compose exec postgres psql -U helpdesk -d helpdesk -c "update tickets set created_at = created_at - interval '4 days', first_responded_at = first_responded_at - interval '4 days', resolved_at = resolved_at - interval '4 days' where number = 'HD-1042'; update ticket_comments set created_at = created_at - interval '4 days' where ticket_id = (select id from tickets where number = 'HD-1042')"
   ```

In tests nothing waits: `TicketJobsTest` moves a `MutableClock` and starts the jobs itself.

### The backend and the AI service

The backend runs with the AI service or without it, and **without it is the default**. That is not
laziness: the AI service is a separate thing to start, and every AI feature is an addition to a
ticket rather than the thing that creates it, so a backend with no AI service is a working helpdesk
with fewer buttons.

**Without it** - nothing to do. `AI_ENABLED=false` in `.env.example`, no address and no secret
needed, and the log says so once at startup:

```
i.g.v.helpdesk.ai.AiClient : The AI service is switched off (AI_ENABLED), so no AI feature will call it
```

**With it.** Start the AI service (below), then put three lines in `.env` - and the secret has to be
the same on both sides:

```ini
AI_ENABLED=true
AI_SERVICE_URL=http://localhost:8000
AI_INTERNAL_TOKEN=<the same value as INTERNAL_TOKEN>
```

Switched on, both the address and the secret are **required**. Leave one out and the backend refuses
to start and names it, the same way it does for the signing key:

```
2 required settings are missing
    AI_SERVICE_URL: the base address of the AI service, for example http://localhost:8000
    AI_INTERNAL_TOKEN: the secret shared with the AI service; it must match INTERNAL_TOKEN there
```

The address must be an absolute `http://` or `https://` one with a host. `localhost:8000` without a
scheme is refused at startup rather than at the first call: it parses as a URI whose *scheme* is
`localhost`, which is the kind of thing that looks right until nothing works.

**What it says once it is on.** Right after the backend is ready it asks the AI service what it is
running with and writes one line about it. This is worth reading: a service that came up on the
scripted provider answers every AI feature from a list and looks perfectly healthy while doing it.

```
i.g.v.h.ai.AiServiceAnnouncer : The AI service answered: provider fake (scripted), embeddings of 768 numbers, prompts none yet
i.g.v.h.ai.AiServiceAnnouncer : The AI service is running the scripted provider, so every AI answer is made up. Set LLM_PROVIDER on the AI service to talk to a real model.
```

If the service is down the backend starts anyway and says that instead - it never waits for it:

```
i.g.v.helpdesk.ai.AiClient     : The AI service at /v1/meta could not be reached (java.net.ConnectException: Connection refused)
i.g.v.h.ai.AiServiceAnnouncer : Could not ask the AI service what it is running with. The backend has started anyway; AI features will answer 503 until the service is back.
```

**When a call fails.** Every way it can go wrong - nothing listening, no answer within 25 seconds, a
`5xx`, a wrong secret, any other `4xx`, a body that will not parse - comes back to the caller as the
same thing, and the details stay in the backend's log:

```json
{ "status": 503, "code": "AI_UNAVAILABLE", "detail": "The AI service cannot be reached right now. Please try again shortly.", "correlationId": "…" }
```

The 25 seconds is longer than the AI service's own 20-second deadline on purpose, so that the
service is the one that gives up, answers with its own error and records which model stalled. The
`correlationId` in that body is the same value the backend sent on to the AI service in
`X-Correlation-Id`, so one word finds the log lines of both services for the same request.

**How much one account may ask for.** 20 AI requests a minute per user, which an agent working a
queue will never notice. Lower it with `AI_RATE_LIMIT_MAX_REQUESTS` and `AI_RATE_LIMIT_WINDOW` if a
provider's free tier runs out. The count is in memory, so restarting the backend clears it.

**In docker compose** the backend reaches the service by name - `docker-compose.yml` sets
`AI_SERVICE_URL=http://ai-service:8000` itself - and the AI service only exists under
`--profile full`. `AI_ENABLED=true` in `.env` with a plain `docker compose up` therefore gives a
backend that starts and logs that it cannot reach the service, which is exactly what it should do.

## Run the AI service

The AI service is a FastAPI application in `ai-service/`. Today it answers three questions: whether it and its database are working, which language model it is configured with, and whether the caller holds the secret it shares with the backend. The features that use the model - classification, retrieval, the assistant - come in the next steps. It needs the database, so start the infrastructure first.

```powershell
docker compose up -d --wait
cd ai-service
uv sync
uv run fastapi dev src/app/main.py --port 8000
```

`uv sync` creates `ai-service/.venv`, fetches Python 3.12 if it is not on the machine yet and installs the exact versions from `uv.lock`. The first run takes a minute, later ones are instant. Stop the service with **Ctrl+C**.

### Useful URLs

| URL | What it shows |
|---|---|
| http://localhost:8000/health | `{"status":"up","provider":"fake","db":true}` when the service and its database are fine, and `503` with `"status":"down"` when the database does not answer. `provider` is the model it is configured with, not a check that the model answers |
| http://localhost:8000/v1/meta | the provider, its two models, the width of an embedding and the version of each feature's prompt. Needs the shared secret |
| http://localhost:8000/docs | Swagger UI: browse the routes and try them in the browser |
| http://localhost:8000/openapi.json | the OpenAPI description as JSON |

### Its settings

The service reads `DATABASE_URL`, `INTERNAL_TOKEN` and `BACKEND_URL`, plus an optional `LOG_LEVEL` and `LLM_PROVIDER` (see [Choosing a language model](#choosing-a-language-model)). It looks at real environment variables first and then at `ai-service/.env` and the repository's own `.env`, so a `.env` copied from `.env.example` is picked up with no extra step. Variables meant for the backend are ignored rather than refused, because that file configures both.

One value in that file is deliberately empty: `AI_INTERNAL_TOKEN` and the `INTERNAL_TOKEN` beside it. A shared secret printed in the repository would let anybody who can reach the service call it, so generate one and put the same value on both lines - `.env.example` has the command for PowerShell and for bash.

Without one of the first three it refuses to start and says which:

```text
The AI service cannot start.
3 required settings are missing.
    DATABASE_URL: the database this service shares with the backend, for example postgresql://helpdesk:helpdesk@localhost:5432/helpdesk
    INTERNAL_TOKEN: the shared secret the backend sends in X-Internal-Token; it must be the backend's own AI_INTERNAL_TOKEN
    BACKEND_URL: the backend's base address, for example http://localhost:8080
```

An empty value counts as missing, and the message never repeats a value: a rejected one may be a mistyped secret.

### Calling a protected route

Every route except `/health` needs the shared secret in an `X-Internal-Token` header. In Swagger UI, click **Authorize** and paste it. From PowerShell, taking it out of `.env`:

```powershell
$token = (Select-String -Path .env -Pattern '^AI_INTERNAL_TOKEN=').Line.Split('=', 2)[1]
curl.exe -s -H "X-Internal-Token: $token" http://localhost:8000/v1/ping
```

That answers `{"status":"ok"}`. Without the header, or with the wrong value, every route answers the same thing:

```json
{ "code": "UNAUTHORIZED", "detail": "A valid X-Internal-Token header is required." }
```

The log says which of the two it was, because that is what you need when the two services disagree about the token.

### Choosing a language model

`LLM_PROVIDER` picks one of three. Anything else and the service stops at startup, naming the variable and the three valid values - the same rule as every other setting.

| `LLM_PROVIDER` | What it talks to | What it needs |
|---|---|---|
| `fake` (default) | nothing. Answers come from a script in `app/llm/fake.py` | nothing |
| `gemini` | Google's hosted models | `GEMINI_API_KEY`, `GEMINI_CHAT_MODEL`, `GEMINI_EMBED_MODEL` |
| `ollama` | a model running on your own machine | `OLLAMA_BASE_URL`, `OLLAMA_CHAT_MODEL`, `OLLAMA_EMBED_MODEL` |

Only the chosen provider's settings are read, so empty `OLLAMA_*` lines are not a problem while Gemini is in use. A provider chosen without them stops the start as well:

```text
The AI service cannot start.
3 required settings are missing.
    GEMINI_API_KEY: a key from Google AI Studio; required when LLM_PROVIDER=gemini
    GEMINI_CHAT_MODEL: the Gemini model that writes, for example gemini-3.5-flash-lite; check which models are free before choosing one
    GEMINI_EMBED_MODEL: the Gemini model that turns text into numbers, for example gemini-embedding-2
```

`GET /v1/meta` and `/health` both report which provider is running, so a service that quietly came up on `fake` is visible rather than looking perfectly healthy while answering everything from a script.

**With Gemini.** Get a key from [Google AI Studio](https://aistudio.google.com/apikey), put it in `.env` as `GEMINI_API_KEY`, and set `LLM_PROVIDER=gemini`. The two model names are in `.env.example`; they are not defaults in the code, because which models exist and which are free changes every few months. The [pricing page](https://aistudio.google.com/docs/pricing) has a "Free Tier" column per model - check it before choosing one.

**With Ollama.** Install [Ollama](https://ollama.com), pull both models, and set `LLM_PROVIDER=ollama`:

```powershell
ollama pull llama3.2:3b
ollama pull nomic-embed-text
ollama list
```

Nothing leaves the machine and there is no quota, which makes it the better choice while working on a prompt. It is slower and the answers are weaker, so the deployment uses Gemini. Running the AI service as a container (the `full` profile) needs `OLLAMA_BASE_URL=http://host.docker.internal:11434`, because inside the container `localhost` is the container; compose uses that as its default.

### Checking a real model by hand

Everything in `tests/` runs against the `fake` provider, so a green test run says nothing about whether your key works, whether the model name is right, or whether you have quota left. `scripts/smoke_llm.py` is the other half: four real calls - a sentence, JSON that fits a schema, a tool call and an embedding - with what came back printed.

```powershell
cd ai-service
uv run python scripts/smoke_llm.py                    # whatever LLM_PROVIDER says
uv run python scripts/smoke_llm.py --provider gemini  # just for this run
uv run python scripts/smoke_llm.py --provider ollama
```

It spends real quota, which is why it is a script you run on purpose: pytest never collects it (it is outside `tests/`) and CI never runs it. Without a key it names the variable to set and stops, and it refuses to run against `fake`, which would print four answers and check nothing.

What a good run looks like:

```text
Provider  gemini
Models    gemini-3.5-flash-lite (chat), gemini-embedding-2 (embedding)

=== JSON that fits a schema
answer  {"category": "Billing / Fees", "priority": "MEDIUM"}
parsed  {'category': 'Billing / Fees', 'priority': 'MEDIUM'}

=== A tool call
wants   get_ticket({'number': 'HD-7'})

=== Embeddings
vectors 2, each 768 long (expected 768)
```

A local model often fails the tool-call check while passing the rest. That is the model, not the service, and the script carries on through all four so you can see which parts work.

### What is recorded about every call

Every call to a model goes through one wrapper that times it and writes a row to `ai.llm_calls`: the feature, the provider, the model that answered, the prompt version, how long it took, the tokens, whether it worked and - when it did not - which kind of failure it was (`timeout`, `refused` or `transport`). A failed call is recorded too; those are the rows worth having.

```powershell
docker compose exec postgres psql -U helpdesk -d helpdesk -c "select created_at, feature, provider, model, latency_ms, success, error from ai.llm_calls order by id desc limit 10"
```

The table is created by the backend's Flyway migration `V16__create_llm_calls.sql`, because the backend owns every migration and the database keeps one history. If writing the row fails, the service logs an error and returns the answer anyway: observability that can take the service down is worse than none.

Generation gives up after 20 seconds and an embedding after 10. Either way the caller gets `503` with `{"code":"AI_UNAVAILABLE"}`, which the backend turns into a 503 of its own, so the browser sees one answer whichever service noticed.

### Run the tests

```powershell
cd ai-service
uv run pytest
uv run ruff check .
uv run ruff format --check .
```

**Docker Desktop must be running**: some tests start their own throw-away PostgreSQL with Testcontainers, the same `pgvector/pgvector` image as compose. The version is read out of `docker-compose.yml` rather than written down a second time, so the two cannot drift apart. One of them (`tests/test_llm_call_log.py`) also applies the backend's own migration files to that database, because `ai.llm_calls` is created in SQL and written from Python, and nothing else would notice the two drifting apart. `uv run ruff format .` without `--check` rewrites the files instead of only reporting them.

To run one file, or everything except the tests that need a database:

```powershell
uv run pytest tests/test_health.py
uv run pytest -m "not integration"
```

### One Windows catch: the event loop

Psycopg's async mode cannot run on the event loop Windows picks by default (`ProactorEventLoop`); every connection fails with *Psycopg cannot use the 'ProactorEventLoop'* and `/health` reports the database as unreachable even though it is right there.

`fastapi dev` reloads on every change, and a reloading uvicorn uses a selector loop, so the command above is fine. Running `uv run uvicorn app.main:app` **without** `--reload` is not: it starts, serves, and cannot reach the database. The tests ask pytest-asyncio for a selector loop for the same reason (`tests/conftest.py`). Linux is unaffected, so the container and the deployment never see this.

## The whole stack in Docker

Everything above runs the backend and the AI service from the command line, which is what you want while writing code. The `full` compose profile instead builds both into container images and runs those, next to the database and the mail server:

```powershell
docker compose --profile full up --build -d
```

The first build takes about three minutes for the backend (it downloads a Java image and all Maven dependencies) and well under one for the AI service; later builds after a code change are quick, because the dependencies stay in Docker's cache. `--build` rebuilds an image when its code changed; without it, Docker reuses the images it already has.

Nothing else changes: the API is on http://localhost:8080 as before, Swagger UI on http://localhost:8080/swagger-ui.html, the AI service on http://localhost:8000, and the emails still land in Mailpit on http://localhost:8025.

To run only one of the two containers, name it: `docker compose --profile full up -d --build ai-service` starts the AI service and the database it waits for, and leaves the backend alone.

On a database that has never been migrated, the AI service reports `"db": false` until the backend has started once: the `vector` type it teaches every connection is created by the backend's first migration. It then recovers by itself, without a restart, because it keeps no connection open while it is idle.

### When to use which

| | Maven wrapper (`.\mvnw.cmd spring-boot:run`) | Container (`--profile full`) |
|---|---|---|
| Writing code | **yes**: restart in seconds, debugger attaches, `dev` profile | no: every change needs an image build |
| Profile | `dev`: reads `.env`, detailed logging, http-friendly cookies | `prod`: no development fallbacks, exactly what a server runs |
| What it proves | the code works | the **deployment** works: the image, the `prod` profile, the health check |
| Use it for | normal development | trying a change to `backend/Dockerfile`, to `application-prod.yml`, or before a deploy |

Only one of the two at a time: both want the same ports, so `--profile full up` fails with `Bind for 0.0.0.0:8080 failed: port is already allocated` while a `spring-boot:run` is still going, and the same happens on 8000 against a running `fastapi dev`. Stop that one first.


Because the container runs the `prod` profile, it ignores `.env` as a file: `docker-compose.yml` reads `.env` itself and passes the values in as environment variables. Two of them are different on purpose, because inside the compose network the services have their own names: the container gets `DB_URL=jdbc:postgresql://postgres:5432/helpdesk` and `MAIL_HOST=mailpit`.

### What you need in `.env`

| Variable | Why |
|---|---|
| `JWT_SECRET` | required, as always (see [JWT secret](#jwt-secret)) |
| `ADMIN_EMAIL`, `ADMIN_PASSWORD` | to get an admin account on the first start |
| `BACKEND_PROFILES` | optional: `prod` (default) or `prod,demo` |
| `DEMO_ADMIN_PASSWORD`, `DEMO_AGENT_PASSWORD`, `DEMO_CUSTOMER_PASSWORD` | required with `prod,demo`. The admin one must not be the default from `.env.example` |
| `AI_INTERNAL_TOKEN` | required by the AI service container: it is the secret it shares with the backend. Empty or missing, and that container stops and says so |

A missing one is not a mystery: the container stops within a second and the log names it.

```
***************************
APPLICATION FAILED TO START
***************************

Description:

A required setting is missing.
    JWT_SECRET: base64 of at least 32 random bytes; it signs the access tokens
```

### With demo data

The [demo data](#demo-data) works the same way in the container. Fill an **empty** database:

```powershell
docker compose down -v                               # deletes all local data
# in .env: BACKEND_PROFILES=prod,demo and the three DEMO_* passwords
docker compose --profile full up --build -d
docker compose logs -f backend
```

The log ends with `Created the demo data: 19 people, 84 tickets, ...`. Without `demo`, or against a database that already has the demo accounts, nothing is created and the log says so. Restarting never duplicates anything.

### Everyday commands for the container

| I want to… | Command |
|---|---|
| See whether it is healthy | `docker compose ps` |
| Follow its log | `docker compose logs -f backend` |
| See the last 50 lines | `docker compose logs --tail 50 backend` |
| Rebuild after a code change | `docker compose --profile full up --build -d backend` |
| Restart it without rebuilding | `docker compose restart backend` |
| Stop it, keep the database running | `docker compose stop backend` |
| Open a shell inside it | `docker compose exec backend sh` |
| Stop everything (data is kept) | `docker compose down` |
| Start again from an empty database | `docker compose down -v` then the `--profile full` command |

The log only ever goes to the screen, never to a file inside the container: a container can be replaced at any moment, and a file inside it would go with it. `docker compose down` removes the container and its log; the database survives in its volume unless you pass `-v`.

`docker compose stop backend` is a clean stop. The container gets a stop signal, the app refuses new requests, finishes the ones it is holding and sends the last emails, and only then exits. The log shows `Commencing graceful shutdown` and `Graceful shutdown complete`. Docker waits 40 seconds for that before it would kill the process, and the app gives itself 25.

### What is inside the image

```powershell
docker compose exec backend id            # uid=10001(helpdesk) ... : not root
docker compose exec backend ls -l /app    # application.jar and lib/, owned by root, read-only
docker image ls --tree helpdesk-backend   # 136 MB to download, about 420 MB on disk
docker image history helpdesk-backend:local   # which layer is how big
```

The application runs as the user `helpdesk`, which has no login shell, and it cannot write to its own files. No `.env` file and no secret is inside the image; every setting arrives as an environment variable when the container starts. Details and the full list of variables are in [DEPLOYMENT.md](DEPLOYMENT.md).

### Building the image by hand

```powershell
docker build -t helpdesk-backend ./backend
```

The build context is `backend/` only, and `backend/.dockerignore` keeps it at about 2.5 MB instead of 161 MB by leaving out `target/`. The build has two stages: a JDK image compiles the jar, and a smaller Java-runtime image receives only the finished application, split into four layers (dependencies, loader, snapshot dependencies, application code). A code change rewrites only the last of those, which is under half a megabyte.

Tests do **not** run during the image build. CI runs `./mvnw -B verify` on every pull request, and the integration tests need their own Docker, which is not available inside a Docker build. Run them yourself before building: see [Run the tests](#run-the-tests).

## Checking dependencies for known vulnerabilities

```powershell
.\scripts\check-dependencies.ps1
```

It resolves the dependencies Maven actually puts on the runtime classpath, asks [osv.dev](https://osv.dev) which of them have known advisories, prints one line per finding and exits non-zero if there are any. OSV aggregates the GitHub Advisory Database among other sources - the same data behind Dependabot alerts - and needs no account or key. The only thing sent is the `group:artifact:version` of each dependency, all public packages.

```powershell
.\scripts\check-dependencies.ps1 -SelfTest
```

Adds two deliberately rotten packages, log4j-core 2.14.1 and jackson-databind 2.9.8, and **fails unless both are reported**. Run it when you have not run the check for a while: "no known vulnerabilities" from a check that has quietly stopped working is the most expensive answer there is.

**Result on 16 December 2026: 121 runtime dependencies, no known vulnerabilities at any severity.** The self-test passed on the same day, so that clean result came from a check that can still see a vulnerability.

Two things it does not cover:

- **The base images.** The Dockerfile pins the JDK and JRE images by digest; nothing watches them for new CVEs yet.
- **The frontend and the AI service.** `npm audit` and a Python equivalent are their own job.

## CI (GitHub Actions)

Every pull request and every push to `main` runs the workflow in `.github/workflows/ci.yml`. Results show up on the PR page (the *Checks* section at the bottom) and under the repository's **Actions** tab. The README badge shows the latest result on `main`.

### What runs

| Job | Runs when | What it does |
|---|---|---|
| `Detect changes` | always | Looks at which files the PR changed (with `dorny/paths-filter`) and tells the other jobs whether to run |
| `Backend (Maven verify)` | the PR changes `backend/**`, `docker-compose.yml`, `scripts/**`, `render.yaml`, `.env.example` or `.github/workflows/**`, and on every push to `main` | Temurin 21 with a Maven cache, then `./mvnw -B verify` in `backend/`: compile, unit tests, integration tests and the jar |
| `Backend (container image)` | the same paths as above | builds `backend/Dockerfile` and checks the image does not run as root |
| `AI service (ruff and pytest)` | the PR changes `ai-service/**`, `docker-compose.yml`, `backend/src/main/resources/db/migration/**` or `.github/workflows/**`, and on every push to `main` | `uv sync --locked`, then `ruff check`, `ruff format --check` and `pytest` in `ai-service/` |
| `ci-ok` | always, after the other jobs | Passes when every job the filter asked for succeeded. A job may only be missing because the filter said this PR does not touch it |

Each job's paths include more than its own folder, because its tests read more than its own folder: the backend's read `scripts/reset-demo-data.sql`, `render.yaml` and `.env.example`, and the AI service's read the database image out of `docker-compose.yml` and the `ai.llm_calls` migration out of `backend/`. A path missing from a filter is how a pull request merges with a green check and nothing run.

The integration tests need no extra setup on GitHub. Ubuntu runners come with Docker, so Testcontainers starts the same `pgvector/pgvector:0.8.7-pg17` container it uses locally.

A PR that only changes docs skips the backend job, and `ci-ok` still passes. On `main` every job always runs, so the badge reflects a full build of the merged code. When I push again to a PR, the older run for that PR is cancelled automatically.

The frontend job is added when that folder exists (the comment in `ci.yml` marks where).

### `ci-ok`: the one required check

`main` is protected: changes only land through a pull request, and the PR can only be merged when the `ci-ok` check is green and the branch is up to date with `main`. Force-pushes and deleting `main` are blocked. Branch protection only knows about `ci-ok`, not the individual jobs. That has two benefits:

- a docs-only PR is never stuck waiting for a check that never runs;
- adding a new job means adding it to `ci-ok`'s `needs` list and to the list it checks; the branch protection settings never change.

`ci-ok` does not simply accept a job that was skipped. It compares every job's result with what the path filter decided, and a job that had to run and did not fails the check, exactly like one that failed. The difference matters: with "skipped is fine" alone, a path missing from a filter means a pull request merges with nothing run and a green check beside it, which is what nearly happened when the backend's tests were reading `scripts/` and `render.yaml` with neither path in the filter, and what `.env.example` was still doing until I checked each path one file at a time. The `Detect changes` job is checked separately, because a crash in it would leave every answer empty and let everything through.

The first lines of each run say what was decided, so a missing job is never a mystery:

```text
backend: true
ai_service: false
```

### Artifacts

Open a run (Actions tab, or *Details* next to a check on the PR) and scroll to **Artifacts** at the bottom of the summary page:

| Artifact | When | Contents |
|---|---|---|
| `backend-coverage` | every backend run that wasn't cancelled | the JaCoCo HTML report. Download, unzip and open `index.html` |
| `backend-test-reports` | only when the backend job failed | Surefire reports (one `.txt` and `.xml` per test class) to see which test failed and why |

Artifacts are kept for 7 days.

### Re-running a run

- In the browser: open the run and click **Re-run jobs** → *Re-run failed jobs* (or *Re-run all jobs*).
- With the GitHub CLI:

  ```powershell
  gh run list --workflow ci.yml --limit 5
  gh run rerun <run-id> --failed
  gh pr checks --watch
  ```

### Actions are pinned to commit SHAs

Every third-party action is referenced by its full commit SHA, with the version in a comment, for example `actions/checkout@3d3c42e... # v7.0.1`. A tag like `v7` can be moved to different code at any time; a commit SHA cannot. Dependabot updates the SHA and the comment together.

### Dependabot

`.github/dependabot.yml` checks for new versions once a week:

| Ecosystem | Folder | Commit / PR prefix |
|---|---|---|
| Maven | `/backend` | `chore(deps)` |
| GitHub Actions | `/` (the workflow files) | `ci(deps)` |

Minor and patch updates of one ecosystem come together in one PR; a major update gets its own PR. One exception: Dependabot ignores new minor and major versions of the Spring Boot parent (for example 4.2 → 4.3). A new Boot line moves Spring, Hibernate, Flyway and more at once, and springdoc must move to its matching line, so I do those upgrades on purpose in their own branch after reading the release notes. Boot patch releases (4.2.0 → 4.2.1) still arrive automatically. At most three Dependabot PRs per ecosystem are open at once. Their PRs run CI like any other, and I merge them the same way. Docker images, pip (AI service) and npm (frontend) are added to the file when those parts of the project exist.

## Common problems

**`error during connect` / `Cannot connect to the Docker daemon` / `open //./pipe/dockerDesktopLinuxEngine`**
Docker Desktop isn't running. Start it from the Start menu, wait for *Engine running*, then run the command again.

**`Bind for 0.0.0.0:5432 failed: port is already allocated`** (or 1025 / 8025)
Another program is using that port, often a PostgreSQL installed directly on Windows. Find it:

```powershell
Get-NetTCPConnection -LocalPort 5432 -State Listen | Select-Object LocalPort, OwningProcess, @{n='Process';e={(Get-Process -Id $_.OwningProcess).ProcessName}}
```

Then either stop that program (for a Windows PostgreSQL service: open *Services*, find `postgresql-x64-…` and stop it), or change the left side of the port mapping in `docker-compose.yml` (for example `"5433:5432"`) and use the new port in `DB_URL` and `DATABASE_URL`.

**`password authentication failed for user "helpdesk"`**
The database was created earlier with different credentials. Reset it (see above), or put the old values back in `.env`.

**A service stays `(unhealthy)` or keeps restarting**
Look at its logs: `docker compose logs postgres` (or `mailpit`). The last lines usually say what went wrong.

**`docker compose` is not recognized**
Your Docker Desktop is too old. Update it. Compose v2 comes with Docker Desktop.

**`Web server failed to start. Port 8080 was already in use.`**
Another backend is still running, maybe in another terminal. Stop it with Ctrl+C there, or find the process:

```powershell
Get-NetTCPConnection -LocalPort 8080 -State Listen | Select-Object LocalPort, OwningProcess, @{n='Process';e={(Get-Process -Id $_.OwningProcess).ProcessName}}
```

**`[WARNING] Could not transfer metadata ... HTTP Status: 401`** during a Maven build
Harmless. Flyway's Maven files list two extra repositories (`flyway-community-db-support` on GitHub Packages and Redgate's `MavenFeed`) that need a login. Maven tries to read an index file from them, gets `401 Unauthorized` and carries on with Maven Central, where every dependency of this project lives. The build result is not affected.

**Backend does not start: `JWT_SECRET is not set` / `is not valid base64` / `must decode to at least 32 bytes`**

The access-token signing key is missing or unusable. Generate one as shown in [JWT secret](#jwt-secret) and put it in `.env`. An old `.env` copied before this setting existed may still hold the placeholder `change-me-...`, which is not base64.

**The `backend` container keeps restarting**
It refuses to start and Docker starts it again (`restart: unless-stopped`). Read the reason once: `docker compose logs backend | Select-String -Pattern "APPLICATION FAILED TO START" -Context 0,12`. Nearly always a missing or wrong setting in `.env`, and the message names it. Fix `.env` and run `docker compose up -d backend` again.

**`docker compose --profile full up` says the backend is unhealthy**
The health check asks `/actuator/health` inside the container and wants `{"status":"UP"}`, which also means the database is reachable. During the first 90 seconds a failing check is expected (the JVM starts and Flyway migrates), so wait. After that, `docker compose logs backend` shows what it cannot reach.

**A code change does not show up in the container**
`docker compose up -d` alone reuses the image that is already built. Add `--build`: `docker compose --profile full up --build -d backend`.

**Backend tests fail with `Could not find a valid Docker environment`**
Testcontainers needs Docker. Start Docker Desktop and run the tests again.

**`java` is not recognized, or `mvnw` says `JAVA_HOME` is not set**
Install Java 21 (see Prerequisites) and open a new PowerShell window so it picks up the new `PATH`.
