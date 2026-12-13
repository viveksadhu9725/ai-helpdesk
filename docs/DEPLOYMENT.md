# Deployment guide

How to run the backend somewhere other than a laptop. It is one container image and a PostgreSQL
database; nothing else is needed.

## The image and what it needs

The image is built from [`backend/Dockerfile`](../backend/Dockerfile) with **`backend/` as the
build context**:

```powershell
docker build -t helpdesk-backend ./backend
```

| | |
|---|---|
| Base image | `eclipse-temurin:21.0.13.1_2-jre-alpine-3.24`, pinned to its digest |
| Size | 136 MB to download, about 420 MB unpacked on disk. Most of it is the Java runtime; this project's dependencies are 66 MB of it, and its own code 0.45 MB |
| Runs as | user `helpdesk`, uid 10001, no login shell. Never root |
| Listens on | port 8080 inside the container (`SERVER_PORT`) |
| Needs | a PostgreSQL 17 database with the `pgvector` extension available |
| Writes | nothing to disk except temporary files in `/tmp`; logs go to standard output |
| Health | `GET /actuator/health` returns `{"status":"UP"}` when the app and its database are both fine. The image checks this itself every 15 seconds |
| Stopping | on `SIGTERM` it stops taking requests and finishes the ones it has, for up to 25 seconds. Give the platform a stop grace period of **40 seconds** |
| Memory | fits 512 MB. The JVM reads the container's limit and takes 60 % of it as its heap |
| Database schema | Flyway migrates it on startup, inside the app. There is no separate migration step |
| Secrets in the image | none. Everything below comes from the environment at startup |

The container **refuses to start** when a required setting is missing, and the log says which
one (see [Missing settings](#missing-settings)). It never starts half-configured.

## Environment variables

"Secret" means: set it in the platform's secret store, never in a file in the repository, and
never paste it into a chat or an issue. The example column shows the *shape* of a value, never a
real one.

### Required

| Variable | Secret | Example shape | What it is |
|---|---|---|---|
| `DB_URL` | no | `jdbc:postgresql://db.example.com:5432/helpdesk?sslmode=require` | JDBC url of the database. Hosted providers usually require `sslmode=require` |
| `DB_USERNAME` | no | `helpdesk` | the database user |
| `DB_PASSWORD` | **yes** | 24 or more random characters | that user's password |
| `JWT_SECRET` | **yes** | base64 of 64 random bytes, e.g. `3Qp…==` (88 characters) | signs the access tokens. Anyone who has it can forge a token for any user. Changing it signs everybody out |

Generate a signing key (never reuse the local one):

```powershell
$b = New-Object byte[] 64; [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b); [Convert]::ToBase64String($b)
```

### Required the first time, to get an admin account

Nobody can sign up as an admin, so the first one is created at startup when the database has no
active admin. Set both **before the first start**; afterwards they do nothing.

| Variable | Secret | Example shape | What it is |
|---|---|---|---|
| `ADMIN_EMAIL` | no | `admin@example.com` | email of the first admin |
| `ADMIN_PASSWORD` | **yes** | 16 random characters, letters and digits | its password. The enforced rule is 8 to 72 characters with at least one letter and one digit, and a password that breaks it stops the startup. Nothing stops you from choosing a short one, so choose a long one |

### Optional, with safe defaults

| Variable | Default | Example shape | What it is |
|---|---|---|---|
| `SPRING_PROFILES_ACTIVE` | `prod` (set in the image) | `prod` or `prod,demo` | which settings file applies. Add `demo` to fill an **empty** database with the demo institute. A name that is not `prod` loads no settings file of its own, but the required settings above are still required, so a typo here fails loudly instead of changing behaviour |
| `SERVER_PORT` | `8080` | `8080` | the port inside the container. The health check follows it |
| `DB_POOL_SIZE` | `10` | `5` | how many database connections the app may hold at once. Keep it below the limit of the database plan |
| `JWT_ACCESS_TTL` | `15m` | `15m` | how long an access token is valid |
| `JWT_REFRESH_TTL` | `7d` | `7d` | how long someone can stay away and still be signed in |
| `MAIL_ENABLED` | `false` | `true` | whether emails are sent at all. Notifications inside the app work either way |
| `JAVA_TOOL_OPTIONS` | empty | `-XX:MaxRAMPercentage=50.0` | extra JVM flags, without rebuilding the image |

### Required when `MAIL_ENABLED=true`

| Variable | Secret | Example shape | What it is |
|---|---|---|---|
| `MAIL_HOST` | no | `smtp.example.com` | the mail server |
| `MAIL_PORT` | no | `587` | its port. **The default is 1025**, which is Mailpit's, so a real provider always needs this |
| `MAIL_FROM` | no | `Helpdesk <help@example.com>` | the sender of every email |
| `APP_BASE_URL` | no | `https://helpdesk.example.com` | where people open the web app. Emails link to it |
| `MAIL_USERNAME` | no | `apikey` | the login of the mail provider, if it wants one |
| `MAIL_PASSWORD` | **yes** | provider's API key or password | that login's password |
| `MAIL_AUTH` | no | `true` | log in to the mail server. Almost every provider needs this |
| `MAIL_STARTTLS` | no | `true` | encrypt the connection to the mail server. Almost every provider needs this |

The app starts without a mail server and stays healthy without one: mail is deliberately not part
of the health check, so a mail outage never gets the app restarted.

### Required when the `demo` profile is on

| Variable | Secret | Example shape | What it is |
|---|---|---|---|
| `DEMO_ADMIN_PASSWORD` | **yes** | 16 random characters, letters and digits | password of the demo admin. Same rule as above. The local default from `.env.example` is refused outside development, because everyone can read it |
| `DEMO_AGENT_PASSWORD` | no | `Demo-agent-2026` | password of the three demo agents. Meant to be shared with visitors |
| `DEMO_CUSTOMER_PASSWORD` | no | `Demo-customer-2026` | password of the fifteen demo customers. Meant to be shared with visitors |

All four passwords (`ADMIN_PASSWORD` included) must be different. The demo data is only created
when the database has no demo accounts yet, so a restart never duplicates it.

### Not needed yet

The browser client does not exist yet, so the API has no list of allowed origins (CORS) to
configure. The frontend task adds that setting, and it will be listed here.

## First deployment, step by step

1. **Create the database.** PostgreSQL 17 with `pgvector` available. Note the host, database name,
   user and password. Write down the JDBC url: `jdbc:postgresql://<host>:<port>/<database>?sslmode=require`.
2. **Generate `JWT_SECRET`** (command above) and keep it in the platform's secret store.
3. **Choose the first admin**: `ADMIN_EMAIL` and a strong `ADMIN_PASSWORD`.
4. **Create the service** from the Dockerfile: Dockerfile path `backend/Dockerfile`, build context
   `backend`. Memory 512 MB is enough. Stop grace period 40 seconds.
5. **Set the environment variables** from the tables above. Start with `MAIL_ENABLED=false` and
   add mail later: fewer things can go wrong at once.
6. **Start it** and watch the log. A healthy first start says, in this order:
   `The following 1 profile is active: "prod"`, `Successfully applied N migrations to schema
   "public"`, `Tomcat started on port 8080`, `Started HelpdeskApplication`, `Created initial admin
   <email>`.
7. **Smoke-test it** (see below).

## Smoke test after every deployment

Real PowerShell, so it runs as written. `curl` in PowerShell is an alias for `Invoke-WebRequest`
and does not understand `-w` or `-o`, which is why these use the cmdlets directly.

```powershell
$base = "https://helpdesk.example.com"

# 1. Is it alive, and is its database reachable?  -> status : UP
Invoke-RestMethod "$base/actuator/health"

# 2. Which build is running?  -> the version from the jar
Invoke-RestMethod "$base/actuator/info"

# 3. Do the API docs load?  -> 200
(Invoke-WebRequest "$base/v3/api-docs").StatusCode
# and open $base/swagger-ui.html in a browser

# 4. Is the API actually closed?  -> 401
try { Invoke-WebRequest "$base/api/v1/tickets" } catch { $_.Exception.Response.StatusCode.value__ }

# 5. Does login work? It asks for the password, so it is not left in the shell history.
$password = Read-Host "admin password" -AsSecureString
$body = @{ email = "admin@example.com"
           password = [Runtime.InteropServices.Marshal]::PtrToStringBSTR(
               [Runtime.InteropServices.Marshal]::SecureStringToBSTR($password)) } | ConvertTo-Json
$login = Invoke-RestMethod -Method Post "$base/api/v1/auth/login" -ContentType "application/json" -Body $body

# 6. Does an authenticated request work?  -> the admin's own account
Invoke-RestMethod "$base/api/v1/auth/me" -Headers @{ Authorization = "Bearer $($login.accessToken)" }
```

In bash, the same six steps with `curl`:

```bash
BASE=https://helpdesk.example.com
curl -s "$BASE/actuator/health"                                  # {"status":"UP"}
curl -s "$BASE/actuator/info"
curl -s -o /dev/null -w '%{http_code}\n' "$BASE/v3/api-docs"     # 200
curl -s -o /dev/null -w '%{http_code}\n' "$BASE/api/v1/tickets"  # 401
read -rsp 'admin password: ' PASSWORD && echo
TOKEN=$(curl -s -X POST "$BASE/api/v1/auth/login" -H 'Content-Type: application/json' \
  --data-raw "{\"email\":\"admin@example.com\",\"password\":\"$PASSWORD\"}" \
  | sed -n 's/.*"accessToken":"\([^"]*\)".*/\1/p')
curl -s "$BASE/api/v1/auth/me" -H "Authorization: Bearer $TOKEN"
```

A deployment counts as good when all six pass. If mail is on, also create a ticket, answer it from
another account and check that the email arrives.

## Missing settings

A container started without `JWT_SECRET` and without the database settings stops in under a
second and says exactly this:

```
***************************
APPLICATION FAILED TO START
***************************

Description:

4 required settings are missing.
    JWT_SECRET: base64 of at least 32 random bytes; it signs the access tokens
    DB_URL: the database, for example jdbc:postgresql://db.example.com:5432/helpdesk
    DB_USERNAME: the database user
    DB_PASSWORD: the password of that user

Action:

Set the settings above as environment variables and start again.
  - in a container or on a hosting platform: the environment of the service;
  - on your own machine: the repository's .env file (see .env.example).
No value of a setting is ever written to the log.
```

No value of a setting is ever logged, so this output is safe to paste into an issue.

Other settings are checked by the code that uses them, and also stop the startup with a message
naming the variable: a signing key that is not base64 or shorter than 256 bits, an admin password
that breaks the password rules, `MAIL_ENABLED=true` without `MAIL_HOST`, `MAIL_FROM` or
`APP_BASE_URL`, and a demo password that is missing, weak, used twice, or the public default.

## Upgrading

1. Build the new image from the commit you want to deploy.
2. Start it with the same environment variables. Flyway applies any new migrations on startup.
3. Watch for `Successfully applied N migrations` and then `Started HelpdeskApplication`.

Migrations are never edited after they are merged, only added, so an older image can keep running
against a newer schema for the length of a rollout. Rolling **back** to an older image is only
safe when no migration ran in between; otherwise restore the database as well.

Nothing is stored inside the container, so replacing it loses nothing. Its log disappears with it,
which is why the platform's log viewer (or a log service) is the only place logs are kept.

## Locally, the same image

`docker compose --profile full up --build` runs this exact image against the local database and
mail server. See [DEVELOPMENT.md](DEVELOPMENT.md#the-whole-stack-in-docker). Use it to try a
change to the Dockerfile or to the `prod` profile before deploying.
