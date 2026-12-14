# Deployment guide

How to put the helpdesk on the internet and keep it there, in the order I actually do it.

It is **one container and one PostgreSQL database**, nothing else:

| | |
|---|---|
| The database | a PostgreSQL project on **Neon**, free plan. Created once, by hand. Part A |
| The web service | the backend container on **Render**, free plan, described by [`render.yaml`](../render.yaml). Part B |
| The image | built from [`backend/Dockerfile`](../backend/Dockerfile) with `backend/` as the build context. Render builds it; nothing is pushed to a registry |
| Deploys after that | every commit on `main` deploys itself |

Before you start you need two free accounts, a GitHub account with this repository, and about
half an hour the first time. **Create the accounts yourself** — these steps never ask you to
paste a secret anywhere except the two dashboards.

> Nothing in this file is a real password, key or connection string, and nothing in it is shaped
> like one. Where a value is needed, it says what kind of value and how long.

---

## Part A — The database, on Neon

### A1. Create the project

1. Sign in at **neon.com** and open the **Neon Console**.
2. Create a new project. In the create-project form:
   - **Name**: `ai-helpdesk`.
   - **Postgres version**: 17. The migrations are written for 17 and the local database is 17.
   - **Region**: the one nearest you, and **write down which one you picked** — Render has to go
     in the same one in Part B, or every query crosses an ocean. From India that is Singapore
     (`ap-southeast-1` on AWS).
3. After it is created, the default database is called **`neondb`** and the default branch is
   called **`production`**. Leave both names alone; nothing here depends on them, but the steps
   below use them.

### A2. Switch on the two extensions

The migrations create what they need themselves, but they can only do that if the role Neon gave
you is allowed to add an extension — and it is. Run this once anyway, so a failing first deploy
can never be about this:

1. In the sidebar open **Postgres database → SQL Editor**.
2. Paste both lines and click **Run**:

```sql
CREATE EXTENSION IF NOT EXISTS vector;
CREATE EXTENSION IF NOT EXISTS pg_trgm;
```

3. It should say it succeeded. If it says *permission denied*, stop here: see
   [Part C, failure 3](#failure-3-flyway-cannot-create-the-extension).

`vector` stores the embeddings the AI features will use; `pg_trgm` is what makes "find this word
anywhere in a ticket" fast. The migrations also create a schema called `ai`, and they do that on
their own.

### A3. Copy the three connection values

Neon shows you one long connection string. The application wants it in three parts, and it wants
the **direct** connection, not the pooled one (why: [DECISIONS D73](DECISIONS.md)).

1. Click **Connect** in the Console nav. The **Connect to your branch** modal opens.
2. Make sure the branch is `production` and the database is `neondb`.
3. **Turn the `Connection pooling` toggle OFF.** It is on by default. With it on, the host name
   gets a `-pooler` in it and some things this application relies on stop working.
4. Switch the snippet to the **`.env`** form. Instead of one string you now see separate lines:
   `PGHOST`, `PGDATABASE`, `PGUSER`, `PGPASSWORD`, `PGPORT=5432`. Four values to copy, and no
   string to take apart by hand.
5. Keep that modal open, or paste the four values into a scratch file you delete afterwards.
   **The password is shown here and you cannot look it up again later** — if you lose it, reset
   it from the roles page and set it again on Render.

These become three settings on Render in Part B:

| Render setting | From Neon | Shape |
|---|---|---|
| `DB_URL` | built from `PGHOST` and `PGDATABASE`: `jdbc:postgresql://<PGHOST>:5432/<PGDATABASE>?sslmode=require` | starts with `jdbc:postgresql://`, ends with `?sslmode=require` |
| `DB_USERNAME` | `PGUSER` | the role name, no password in it |
| `DB_PASSWORD` | `PGPASSWORD` | the password, on its own |

Three things people get wrong here, all of which fail at startup with a clear message:

- The string Neon shows starts with `postgresql://`. **`DB_URL` has to start with
  `jdbc:postgresql://`** — the Java driver does not understand the other one at all.
- `DB_URL` carries **no username and no password**. They are their own settings.
- Keep `?sslmode=require`. Neon refuses a connection that is not encrypted. A `&channel_binding=require`
  copied along with it does no harm — the Java driver ignores what it does not know — but it is
  easier to read without it.

---

## Part B — The web service, on Render

### B1. Generate the secrets, on your own machine

Four values have to be invented before the service exists. Generate them in PowerShell, in one
window, and paste each straight into Render. Do not put them in a file in the repository, and do
not send them through a chat.

**The token signing key** (`JWT_SECRET`) — 88 characters of base64. Anyone holding it can sign in
as anybody, and changing it signs everyone out:

```powershell
$bytes = New-Object byte[] 64; [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes); [Convert]::ToBase64String($bytes)
```

**Two admin passwords** (`ADMIN_PASSWORD`, the real admin, and `DEMO_ADMIN_PASSWORD`, the demo
one) — run this twice and keep both answers apart. 20 characters, letters and digits only, no
characters that look like each other:

```powershell
$chars = 'abcdefghijkmnopqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789'.ToCharArray()
$rng = [Security.Cryptography.RandomNumberGenerator]::Create()
do {
  $password = ''
  while ($password.Length -lt 20) {
    $byte = New-Object byte[] 1
    $rng.GetBytes($byte)
    if ($byte[0] -lt 228) { $password += $chars[$byte[0] % $chars.Length] }
  }
} until (($password -match '[A-Za-z]') -and ($password -match '[0-9]'))
$password
```

**Two demo passwords** (`DEMO_AGENT_PASSWORD`, `DEMO_CUSTOMER_PASSWORD`) — these go in the README
for visitors to use, so pick them yourself and make them easy to type. Something in the shape of
a word, a hyphen and a year works. They have to follow the same rule as any password here: 8 to
72 characters, at least one letter and at least one digit.

**All four passwords must be different from each other.** The application checks that and refuses
to start otherwise, on purpose: the two demo ones get published, and neither may open an admin
account.

Keep all five values in your password manager before you leave this step. Render will not show
them to you again either.

### B2. Create the service from the blueprint

1. In the Render Dashboard click **New → Blueprint**.
2. Click **Connect** next to this repository. Render finds `render.yaml` at the root by itself;
   the **Blueprint Path** field is only for a file somewhere else.
3. Give the blueprint a name and make sure the branch is `main`.
4. Render reads the file and lists what it will create: one web service, `ai-helpdesk-api`, free
   plan, region as written in the file. Check two things on this screen:
   - **The region is the one you chose on Neon.** It cannot be changed later, only recreated.
   - **The plan shown really is `Free`.** Render's documentation lists the five regions, and
     separately lists the free instance type as 0.1 CPU / 512 MB, but it never says the free type
     is offered in all five — so I could not confirm Singapore from the documentation. This screen
     is the first place that tells the truth.

   If either is wrong, change `region:` in `render.yaml` to a region that offers the free type,
   push, and start this step again. Nothing has been created yet, so there is nothing to undo.
5. Nine settings in the file are marked "ask me" rather than written down. Render asks for them
   while it creates the service. Fill in all nine from the table below.
6. Click **Deploy Blueprint**.

If Render creates the service *without* asking for the nine, the first deploy will stop with
`APPLICATION FAILED TO START` and name what is missing — that is the application refusing to run
half-configured, not a broken deploy. Open the service → **Environment**, add them there, and
deploy again. (Render only takes "ask me" values while it is first creating a service; after
that they are set on the service by hand.)

### B3. The nine settings to type, in this order

| # | Setting | Secret | Value |
|---|---|---|---|
| 1 | `DB_URL` | no | `jdbc:postgresql://<PGHOST>:5432/<PGDATABASE>?sslmode=require` from A3 |
| 2 | `DB_USERNAME` | no | `PGUSER` from A3 |
| 3 | `DB_PASSWORD` | **yes** | `PGPASSWORD` from A3 |
| 4 | `JWT_SECRET` | **yes** | the 88 characters of base64 from B1 |
| 5 | `ADMIN_EMAIL` | no | your own email address. This is the real admin account |
| 6 | `ADMIN_PASSWORD` | **yes** | the first 20-character password from B1 |
| 7 | `DEMO_ADMIN_PASSWORD` | **yes** | the second one. Never published |
| 8 | `DEMO_AGENT_PASSWORD` | no | the one you chose for visitors to sign in as an agent |
| 9 | `DEMO_CUSTOMER_PASSWORD` | no | the one you chose for visitors to sign in as a customer |

Three more are already in `render.yaml` with their values and need no typing:
`SPRING_PROFILES_ACTIVE=prod,demo`, `DB_POOL_SIZE=5`, `MAIL_ENABLED=false`. Every other setting
has a sensible default; the full list is in the [appendix](#appendix-every-setting).

---

## Part C — The first deploy

**Expect a few minutes, and do not touch anything.** Two parts:

- **The build.** Render builds the image on its own machines. The first deploy of this service -
  build and start together, until the service was live and answering - took **3 minutes 3 seconds**
  by Render's own clock. On my machine a build from nothing takes about three minutes and one after
  a code-only change under a minute.
- **The start.** On the live service, waking from sleep takes about **a minute and a half**: two
  wakes, each after 18 minutes of idle, answered in **87.5 s** and **88.6 s**. That covers both
  halves of the wait, the platform restoring the stopped instance and the application starting on
  top of it.

  The same image, in a container held to this plan's limits on my machine
  (`--cpus 0.1 --memory 512m`), takes much longer: 247 s on a first start against an empty database
  and 198 s on a restart, using 280 MB of its 512 MB. Those numbers are a **floor on how slow a
  start can be**, not a prediction of this one: Docker's `--cpus 0.1` is a hard ceiling and this
  platform's tenth of a CPU is burstier. By **at least two and a half times** - and the true figure
  is larger, because the 87.5 s also pays for restoring the instance, which the application's own
  start does not. I did not measure where the line between the two falls, so that is as far as
  these numbers go. They are still the ones the JVM tuning was chosen on, because there one thing
  changes at a time.

  Either way it is not the database work that costs it. Of that local first start, the fifteen
  migrations took 12 seconds - under 2 of them actually running SQL - writing the demo data took 21,
  and hashing the first admin's password took 12. A restart skips the last two entirely, and that
  buys less than it sounds: the three restarts I timed came out at 198, 221 and 237 seconds against
  the 247 of a first start, so 10 to 50 seconds - about the 33 seconds of work they skip, and well
  inside how much two identical runs differ anyway. The cost is the application's own start: a full
  minute before it so much as opens a database connection, then nearly two minutes of Hibernate,
  security and API docs before Tomcat begins listening.

So later deploys are quicker in the build, and much the same in the start. The start is itself the
result of tuning: before I stopped the JVM's optimising compiler from competing with the startup for
the same tenth of a CPU, that local first start took 442 s instead of 247.

Watch the **Logs** page of the service. These are the lines of a healthy first start, in the order
they really come out:

```
Starting HelpdeskApplication v0.0.1-SNAPSHOT using Java 21.0.13.1 with PID 1 ...
The following 2 profiles are active: "prod", "demo"
HikariPool-1 - Starting...
Successfully applied 15 migrations to schema "public"
Emails about tickets are switched off
Tomcat started on port 10000 (http) with context path '/'
Started HelpdeskApplication in ... seconds
Created initial admin <your email>
Created the demo data: 19 people, 84 tickets, 208 comments and 676 history entries in ... ms
```

Note the order of the last three: Spring says `Started` and *then* creates the admin and the demo
data. So it is listening, and answering, for a little over half a minute before the demo is in the
database - 33 seconds on the start I measured - and `/actuator/health` only answers `UP` once the
database is free again, because it checks the database too.

That is also the one rough edge of this plan. Render scores a health check as passed only if it
answers within **five seconds**, and a tenth of a CPU busy writing the demo data does not always
manage that. It does not matter, because Render keeps trying for 15 minutes and then gives up: a
few scored-as-failed probes at the start of the very first deploy are normal, and the deploy goes
live as soon as one gets through. While it waits, Render sends no traffic to the new instance and
keeps the old one answering; if nothing gets through in 15 minutes it cancels the deploy and the
previous version stays live. On the very first deploy there is no previous version, so a failure
there means the service simply does not answer yet.

The three failures worth knowing:

### Failure 1: `APPLICATION FAILED TO START`, "N required settings are missing"

The log then names each one, for example `DB_URL: the database, for example jdbc:postgresql://...`.
Nothing was written to the database and no value of any setting is ever logged, so this output is
safe to paste into an issue.

**Fix:** service → **Environment**, add exactly the names it listed (watch for a trailing space
in a pasted value), **Save**, and the service redeploys itself.

### Failure 2: the service never answers, and the log keeps saying it cannot connect

Usually one of three things in `DB_URL`:

| What you see | What it is |
|---|---|
| `No suitable driver found for postgresql://...` | the URL still starts with `postgresql://`. It must be `jdbc:postgresql://` |
| `The server does not support SSL` / `SSL connection required` | `?sslmode=require` is missing |
| `password authentication failed for user "..."` | `DB_USERNAME` / `DB_PASSWORD` do not match, or the password was copied with a character missing. Reset the role's password on Neon and set it again here |

**Fix:** correct the setting and deploy again. A connection that times out instead of failing
points at the region: check the service is in the region you chose on Neon.

### Failure 3: Flyway cannot create the extension

`ERROR: permission denied to create extension "vector"`, and the deploy stops with Flyway
somewhere in the message.

**Fix:** run the two `CREATE EXTENSION` lines from [A2](#a2-switch-on-the-two-extensions)
yourself in Neon's **SQL Editor**, then **Manual Deploy → Deploy latest commit**. The migration
that needs them says `IF NOT EXISTS`, so it is happy to find them already there.

---

## Part D — Smoke test after a deploy

Render gives the service an address ending in `.onrender.com`. Take it from the top of the
service page; everything below calls it `$base`.

### In a browser

1. `<address>/actuator/health` → `{"groups":["liveness","readiness"],"status":"UP"}`. If this is
   the first request in a while, be patient: the instance was asleep, and coming back took
   **87.5 s** and **88.6 s** on the two wakes I timed. Leave the tab loading rather than reloading
   it — a reload does not make it quicker and only makes it look broken.
2. `<address>/swagger-ui.html` → the API docs load, over **https**, with the padlock. The very
   first `/v3/api-docs` after a start takes about **13 s** while springdoc builds the document;
   every call after that is under half a second. So a visitor who opens Swagger UI as the first
   thing after a quiet spell pays the wake *and* that, one after the other.
3. In Swagger UI, open **POST /api/v1/auth/login** → **Try it out** and sign in as the demo
   customer `aarav.mehta@northbridge.example` with `DEMO_CUSTOMER_PASSWORD`. You should get an
   `accessToken` back, not a 401. (Every demo address ends in `.example`, a domain nobody can
   own, so no email can ever reach a real person.)
4. Check the address that Swagger UI itself calls: `<address>/v3/api-docs` and look at its
   `servers` entry. It must say `https://`. This is not cosmetic and it is not a test of the proxy
   settings either — it is the step that tells you **"Try it out" above can work at all.** Swagger UI
   is served over `https`, so if this entry says `http://` the browser refuses every request it
   makes, with nothing in the page to explain why. It said `http://` once, for twenty minutes, after
   `server.request.header.forwarded.strategy` was set to `none` in the belief that `none` was the
   same as leaving it out. It is not; see [DECISIONS D76](DECISIONS.md). If this says `http://`, that
   setting is the first place to look.

### In PowerShell

Real PowerShell, so it runs as written: `curl` there is an alias for `Invoke-WebRequest` and does
not understand `-w` or `-o`, which is why these use the cmdlets.

```powershell
$base = "https://<your-service>.onrender.com"

# 1. Is it alive, and is its database reachable?  -> status : UP   (slow if it was asleep)
Measure-Command { Invoke-RestMethod "$base/actuator/health" } | Select-Object TotalSeconds
Invoke-RestMethod "$base/actuator/health"

# 2. Which build is running?  -> the version from the jar
Invoke-RestMethod "$base/actuator/info"

# 3. Do the API docs load, and do they say https?  -> 200, then https://...
(Invoke-WebRequest "$base/v3/api-docs").StatusCode
(Invoke-RestMethod "$base/v3/api-docs").servers.url

# 4. Is the API actually closed?  -> 401
try { Invoke-WebRequest "$base/api/v1/tickets" } catch { $_.Exception.Response.StatusCode.value__ }

# 5. Sign in as the demo customer. It asks for the password, so it stays out of the history.
$password = Read-Host "demo customer password" -AsSecureString
$body = @{ email = "aarav.mehta@northbridge.example"
           password = [Runtime.InteropServices.Marshal]::PtrToStringBSTR(
               [Runtime.InteropServices.Marshal]::SecureStringToBSTR($password)) } | ConvertTo-Json
$login = Invoke-RestMethod -Method Post "$base/api/v1/auth/login" -ContentType "application/json" -Body $body
$auth = @{ Authorization = "Bearer $($login.accessToken)" }

# 6. Who am I?  -> the demo customer's own account
Invoke-RestMethod "$base/api/v1/auth/me" -Headers $auth

# 7. What can this customer see?  -> only their own tickets, a handful of them.
# Roles are enforced here, so this is NOT the way to count the demo data: the whole institute
# is visible to an agent, which the agent step at the end of this part checks.
(Invoke-RestMethod "$base/api/v1/tickets" -Headers $auth).totalElements

# 8. Raise a ticket, and read it back
$ticket = Invoke-RestMethod -Method Post "$base/api/v1/tickets" -Headers $auth -ContentType "application/json" `
  -Body (@{ title = "Smoke test"; description = "Raised by the deployment smoke test." } | ConvertTo-Json)
$ticket.number
Invoke-RestMethod "$base/api/v1/tickets/$($ticket.id)" -Headers $auth | Select-Object number, status, priority

# 9. Did the refresh cookie come back as Secure and HttpOnly?  -> both true
$web = New-Object Microsoft.PowerShell.Commands.WebRequestSession
Invoke-WebRequest -Method Post "$base/api/v1/auth/login" -ContentType "application/json" -Body $body -WebSession $web | Out-Null
$web.Cookies.GetAllCookies() | Where-Object Name -eq "helpdesk_refresh" | Select-Object Name, Secure, HttpOnly, Path, Expires

# 10. Does the login rate limit work?  -> expect "401 401 401 401 401 429", three times over
# The limit counts failed attempts per client address and email. The address comes from
# CF-Connecting-IP, which the CDN in front sets itself and refuses to accept from a client, so it is
# the visitor's own address and holds still across a burst (DECISIONS D78). Each burst uses a
# different email, so each gets its own window of five.
#
# A sixth 401 instead of the 429 means the address stopped resolving - the header is gone, the
# profile changed, or the service moved to a platform that does not send it. That is the failure
# this step exists to catch, and it is the state the demo was in before H-021.
#
# The second and third bursts are the ones worth keeping: X-Forwarded-For is not read at all any
# more, so forging it - varying or fixed - must change nothing. If the fixed-forgery burst ever
# differs from the other two, something has started believing a client-written header. None of the
# three addresses belongs to an account, so only the password can fail and nothing real is ever
# locked.
#
# The fourth line checks the premise the whole arrangement rests on, which no test in the repository
# can reach: that the CDN refuses to pass a CF-Connecting-IP a client wrote. Expect 403 - and the
# body "error code: 1000" if you look - rather than any answer from the application. A 401 here means
# the request reached the application carrying a client's own address, which is the one result that
# makes the three bursts above meaningless.
$probe1 = @{ email = "rate-check@northbridge.example";   password = "not-the-password-9" } | ConvertTo-Json
$probe2 = @{ email = "rate-check-2@northbridge.example"; password = "not-the-password-9" } | ConvertTo-Json
$probe3 = @{ email = "rate-check-3@northbridge.example"; password = "not-the-password-9" } | ConvertTo-Json
function Try-Login($body, $headers) {
    try   { (Invoke-WebRequest -Method Post "$base/api/v1/auth/login" -ContentType "application/json" -Body $body -Headers $headers).StatusCode }
    catch { $_.Exception.Response.StatusCode.value__ }
}
"no header      : " + ((1..6 | ForEach-Object { Try-Login $probe1 @{} }) -join " ")
"forgery varies : " + ((1..6 | ForEach-Object { Try-Login $probe2 @{ "X-Forwarded-For" = "203.0.113.$_" } }) -join " ")
"forgery fixed  : " + ((1..6 | ForEach-Object { Try-Login $probe3 @{ "X-Forwarded-For" = "203.0.113.99" } }) -join " ")
"client-ip forged: " + (Try-Login $probe1 @{ "CF-Connecting-IP" = "203.0.113.99" })   # -> 403 from the edge

# 11. Sign-up, and the two ways it should refuse.  -> 400, 400, 201, 409
# Last on purpose: this is the only step that leaves something behind. The address is on
# `.example`, which can receive no mail by definition, and the password is made here and kept
# nowhere - the account itself goes at the next demo reset, and until then nobody holds its
# password, which is the point.
$pw  = "Aa1" + (-join ([char[]]"abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789" | Get-Random -Count 14))
$new = "signup-check@northbridge.example"
function Try-Register($body) {
    try   { (Invoke-WebRequest -Method Post "$base/api/v1/auth/register" -ContentType "application/json" -Body $body).StatusCode }
    catch { $_.Exception.Response.StatusCode.value__ }
}
"no digit   -> " + (Try-Register (@{ email = "weak@northbridge.example"; password = "onlyletters"; fullName = "Weak" } | ConvertTo-Json))
"bad email  -> " + (Try-Register (@{ email = "not-an-email";             password = $pw;          fullName = "Bad"  } | ConvertTo-Json))
$signup = @{ email = $new; password = $pw; fullName = "Signup Check" } | ConvertTo-Json
"sign-up    -> " + (Try-Register $signup)
"again      -> " + (Try-Register $signup)
```

A deployment counts as good when all eleven pass. Then sign in as the demo **agent**
`kavita.iyer@northbridge.example` (with `DEMO_AGENT_PASSWORD`) and check three things an agent can
see and a customer cannot:

- `GET /api/v1/tickets` → **84** seeded tickets, plus whatever visitors have added since. Just
  after a seed the split is 9 open, 11 in progress, 5 waiting on the customer, 7 resolved and 52
  closed, with 9 of them unassigned. Expect the resolved ones to drain into closed over the days
  that follow, with nobody touching anything: `ticket.auto_close_days` is 3, and the hourly job
  closes a resolved ticket once it has been resolved that long. So the total and the shape are what
  to check, not the exact split - a total above 84 means visitors have been busy, and a total under
  it means something is wrong.
- `GET /api/v1/reports/summary` → the numbers of the last 30 days. A customer gets `403` here.
- Answer the ticket from step 8: assign it, comment on it, set it to `RESOLVED`. Then the
  customer's `GET /api/v1/notifications` has four new unread entries - assigned, in progress,
  replied, resolved - and `GET /api/v1/tickets/<id>/events` shows the history as the agent (a
  customer gets `403`: the history is agent-only). That is the part that has to keep working with
  email switched off.

**Nothing may be sent by email, and nothing may fail because of it.** The log must hold
`Emails about tickets are switched off` and not a single mail error.

---

## Part E — Living with it

### Deploy a change

Push to `main`. That is all: Render builds the new image and swaps it in once
`/actuator/health` answers. To deploy without a new commit, or to retry: service →
**Manual Deploy → Deploy latest commit**. **Clear build cache & deploy** is for when a build
behaves differently from the same build locally.

### Go back to the previous version

Service → **Deploys** → find the last deploy that worked → **Rollback** → **Rollback to this
deploy**. Two things to know: a rollback switches auto-deploy **off** (turn it back on under
**Settings**), and on the free plan only the two most recent previous deploys can be rolled back
to.

A rollback only moves the application. It does not undo a migration, and migrations are only ever
added, never changed, so an older image runs happily against a newer schema. If a deploy added a
migration you want gone, restore the database as well.

### Read the logs

Service → **Logs**. It is a search box, not just a wall of text:

| To see | Type in the box |
|---|---|
| only problems | `level:error` |
| warnings as well | `level:warn level:error` |
| what one ticket did | the ticket number, for example `HD-1042` |
| the start-up | `Started HelpdeskApplication` |

Top right is the time range, default **Last hour**; **Live tail** follows new lines. Logs are
kept for days, not forever, and a restart does not keep the old instance's lines — nothing is
written to a file inside the container on purpose, because the container can be replaced at any
moment.

### Reset the demo data

The demo ages: its tickets were "two months of an institute" on the day it was seeded, and
visitors leave their own tickets behind. To put it back to day one:

1. Neon Console → **Postgres database → SQL Editor**.
2. Paste the whole of [`scripts/reset-demo-data.sql`](../scripts/reset-demo-data.sql) and click
   **Run**. It is one transaction: either all of it happens or none of it.
3. Render → the service → **Manual Deploy → Restart service**.

On that start the application creates the real admin again from `ADMIN_EMAIL` and
`ADMIN_PASSWORD`, and fills the institute again from the three `DEMO_*` passwords. Those five
settings must still be on the service, or you get an empty helpdesk with no way in.

**It deletes every account, ticket and comment, mine included, and cannot be undone.** That is
why it is a file you paste into a database editor and not a button in the application: a visitor
has no way to reach it, and the only people who can run it are those who can already sign in to
the database. There is deliberately no endpoint for it (see [DECISIONS D75](DECISIONS.md)).

### What the free plans actually mean

| | |
|---|---|
| **The service sleeps** | after 15 minutes with no request, and the next visitor waits for it, watching a loading page. Measured on this service, twice: **87.5 s** and **88.6 s** from the first request after 18 minutes of idle to the answer, which covers both the platform restoring the instance and the application starting on top of it. Render's own documentation puts the restore at about a minute on its own; I did not measure where the line falls, so how much of the 87.5 s is the application is not something this number can tell you. Expect the first visit after a quiet spell to take a minute and a half, not to be instant - and there is no way around it on this plan other than paying. Warm requests after that were 0.14-0.36 s |
| **The database sleeps too** | after about 5 minutes with no query, and waking it does not show. Measured on this service with the application still awake and the database left idle for 8 minutes: the first query answered in **0.33 s**, against 0.13-0.31 s for the ones straight after it. That first one also had to open a brand-new connection, because the pool deliberately keeps none while nothing is happening ([DECISIONS D73](DECISIONS.md)) - so connecting, waking and querying together land inside the spread of a warm request rather than outside it. Nothing to do about it, and nothing to worry about |
| **The jobs do not run while it sleeps** | missed deadlines are marked every minute and resolved tickets close every hour — but only while the service is awake. After a long sleep they all catch up at once, within a minute or an hour of the first visitor |
| **750 instance hours a month** | the whole workspace, not per service. A sleeping service uses none. One service that never slept would use about 730, so this is comfortable — but a second free web service alongside it would not be |
| **The disk is not kept** | nothing is stored in the container. Every deploy, restart and sleep starts with an empty filesystem. Everything that matters is in the database |
| **No email** | outbound SMTP (ports 25, 465 and 587) is blocked on free instances. Notifications inside the app are unaffected |
| **About 1 GB of database** | plenty: the demo is a few megabytes |
| **Logs for days** | not months. Anything worth keeping has to be copied out |

### Switch email on later

Two ways, and only the first is a setting:

1. **A paid instance.** Ports 465 and 587 open up (25 stays blocked everywhere). Then set
   `MAIL_ENABLED=true` plus `MAIL_HOST`, `MAIL_PORT` (**587**, not the default 1025, which is the
   local test server's), `MAIL_FROM`, `APP_BASE_URL`, `MAIL_USERNAME`, `MAIL_PASSWORD`,
   `MAIL_AUTH=true` and `MAIL_STARTTLS=true`. No code changes. The application starts without a
   mail server and stays healthy without one: mail is deliberately not part of the health check,
   so a mail outage never gets the service restarted.
2. **A provider that takes email over HTTPS** instead of SMTP, which no plan blocks. That needs a
   sender of our own in place of `JavaMailSender`, so it is a task and not a setting.

---

## Known limits, and what to do about them

Two of these were open questions until the service was live. The live site settled both, and one of
them came back as a no.

- **The login rate limit leans on one header this platform happens to send.** The limit counts
  failed attempts per client address and email, and the address a request arrives from here is the
  CDN's edge, out of a pool - six requests from one client resolved to four different addresses, so
  for a while every attempt opened a counting window of its own and **twenty failed logins for one
  email produced no `429` at all.**

  It works now: the production profile asks Tomcat for `CF-Connecting-IP`, which the CDN sets itself
  and **refuses to accept from a client** - a request carrying one is turned away at the edge with
  `403` and `error code: 1000`. That last part is a property of the edge and not of this
  application: a request that never passes the edge carries whatever header its sender typed.

  So `internal-proxies` is written out as `127.0.0.1/32, ::1/128` rather than left at Tomcat's
  default, which trusts nine ranges including the `172.16.0.0/12` that a Docker bridge sits in. This
  profile is also what the published image and `docker compose --profile full up` run, with no CDN
  in front - at the default, a client of such a deployment could name its own address and skip the
  limit entirely. Only the loopback peer is trusted now, which is what the measurement showed the
  request arrives on. Telling Tomcat to believe `X-Forwarded-For` from the CDN's ranges instead
  would also have worked for the hosted demo and was refused: it is only safe if nothing but the CDN
  can open a connection to the container, and nothing establishes that.

  The limit therefore travels with this CDN and not with the application. On a platform that sends
  no such header, `remote-ip-header` names a header nobody sends; a client that sends nothing falls
  back to the peer, which is where this started, and a client that sends the header itself is
  refused only for as long as the trusted-peer list stays loopback-only.

  Step 10 of [Part D](#part-d--smoke-test-after-a-deploy) is what catches a move: five `401`s and a
  `429` means it works, six `401`s means the address has stopped resolving, and the forged
  `CF-Connecting-IP` on the last line must come back `403` from the edge rather than anything at all
  from the application. [DECISIONS D78](DECISIONS.md) has the full measurement, D76 the dead ends.

  What applies regardless: BCrypt's cost is deliberately paid even for an email nobody has
  registered, so attempts cannot be told apart by timing, and passwords must be 8 to 72 characters
  with a letter and a digit. The limit is also per instance and in memory, so a second instance
  would double it.

- **The `servers` entry in `/v3/api-docs` — says `https://` today, and is not a measuring
  instrument.** Earlier versions of this guide warned it might say `http://` behind the proxy, and
  for two hours during H-020d it did. What it reports is springdoc's own reading of a request rather
  than the server's, so it cannot be used to find out what the application received - it has been
  seen echoing an `X-Forwarded-Host` in a configuration where the server was given no host header to
  apply at all. The scheme itself is rewritten by Tomcat's valve from `X-Forwarded-Proto`, and
  `ForwardedHeadersTest` pins that the application still reads a forwarded request as secure.

One limit is real and left alone on purpose:

- **`X-Forwarded-Host` is passed through from the client.** The platform does not strip it, so a
  request sent with `X-Forwarded-Host: forged.example` gets `https://forged.example` back in the
  `servers` entry of its own `/v3/api-docs` response. It is cosmetic: it changes only that caller's
  own response, and nothing in the application builds a link from it — emails use `APP_BASE_URL`.
  Pinning the address would mean one more setting per environment, and it is worth knowing that it
  would also decouple step 4 from forwarded headers entirely — which is half of what
  [DECISIONS D76](DECISIONS.md) leaves for the hardening task.

---

## Appendix: every setting

"Secret" means: type it into the dashboard, never into a file in the repository, and never into a
chat or an issue. The example column shows the *kind* of value, never a real one.

### Required

| Variable | Secret | Shape | What it is |
|---|---|---|---|
| `DB_URL` | no | `jdbc:postgresql://host:5432/db?sslmode=require` | JDBC url of the database. Hosted providers require `sslmode=require` |
| `DB_USERNAME` | no | a role name | the database user |
| `DB_PASSWORD` | **yes** | 24 or more random characters | that user's password |
| `JWT_SECRET` | **yes** | 88 characters of base64 (64 random bytes) | signs the access tokens. Anyone who has it can forge a token for any user; changing it signs everybody out |

### Required the first time, to get an admin account

Nobody can sign up as an admin, so the first one is created at startup when the database has no
active admin. Set both **before the first start**; afterwards they do nothing.

| Variable | Secret | Shape | What it is |
|---|---|---|---|
| `ADMIN_EMAIL` | no | an email address | email of the first admin |
| `ADMIN_PASSWORD` | **yes** | 20 random letters and digits | its password. The enforced rule is 8 to 72 characters with at least one letter and one digit, so nothing stops you choosing a short one. Choose a long one |

### Optional, with safe defaults

| Variable | Default | What it is |
|---|---|---|
| `SPRING_PROFILES_ACTIVE` | `prod` (set in the image) | which settings file applies. `prod,demo` also fills an **empty** database with the demo institute. A name that is not `prod` loads no settings file of its own, but the required settings above are still required, so a typo fails loudly instead of changing behaviour |
| `PORT` | `8080` | the port the server listens on. Hosting platforms set this themselves and then check that something is there. `SERVER_PORT` does the same and overrides it |
| `DB_POOL_SIZE` | `10` | how many database connections the app may hold at once. Keep it well below the database's own limit. `render.yaml` sets 5 |
| `JWT_ACCESS_TTL` | `15m` | how long an access token is valid |
| `JWT_REFRESH_TTL` | `7d` | how long someone can stay away and still be signed in |
| `MAIL_ENABLED` | `false` | whether emails are sent at all. Notifications inside the app work either way |
| `JAVA_TOOL_OPTIONS` | empty | extra JVM flags, without rebuilding the image. It can only add: the JVM reads it before the image's own flags, so it cannot change `MaxRAMPercentage`, `ExitOnOutOfMemoryError`, `TieredStopAtLevel` or the time zone - those live in the Dockerfile's `ENTRYPOINT` |

### Required when `MAIL_ENABLED=true`

| Variable | Secret | Shape | What it is |
|---|---|---|---|
| `MAIL_HOST` | no | a host name | the mail server |
| `MAIL_PORT` | no | `587` | its port. **The default is 1025**, the local test server's, so a real provider always needs this |
| `MAIL_FROM` | no | `Helpdesk <help@example.com>` | the sender of every email |
| `APP_BASE_URL` | no | `https://helpdesk.example.com` | where people open the web app. Emails link to it |
| `MAIL_USERNAME` | no | a login name | the login of the mail provider, if it wants one |
| `MAIL_PASSWORD` | **yes** | the provider's API key or password | that login's password |
| `MAIL_AUTH` | no | `true` | log in to the mail server. Almost every provider needs this |
| `MAIL_STARTTLS` | no | `true` | encrypt the connection to the mail server. Almost every provider needs this |

### Required when the `demo` profile is on

| Variable | Secret | What it is |
|---|---|---|
| `DEMO_ADMIN_PASSWORD` | **yes** | password of the demo admin. The local default from `.env.example` is refused outside development, because everyone can read it |
| `DEMO_AGENT_PASSWORD` | no | password of the three demo agents. Meant to be shared with visitors |
| `DEMO_CUSTOMER_PASSWORD` | no | password of the fifteen demo customers. Meant to be shared with visitors |

All four passwords (`ADMIN_PASSWORD` included) must be different. The demo data is only created
when the database has no demo accounts yet, so a restart never duplicates it.

### Not needed yet

The browser client does not exist, so the API has no list of allowed origins (CORS) to configure.
The frontend task adds that setting, and it will be listed here.

---

## Appendix: the image, and what it needs

```powershell
docker build -t helpdesk-backend ./backend
```

| | |
|---|---|
| Base image | `eclipse-temurin:21.0.13.1_2-jre-alpine-3.24`, pinned to its digest |
| Size | 136 MB to download, about 420 MB unpacked on disk. Most of it is the Java runtime; this project's dependencies are 66 MB of it, and its own code 0.45 MB |
| Runs as | user `helpdesk`, uid 10001, no login shell. Never root |
| Listens on | `PORT` if it is set, otherwise 8080. No port is fixed in the image |
| Needs | a PostgreSQL 17 database that allows the `vector` and `pg_trgm` extensions |
| Writes | nothing to disk except temporary files in `/tmp`; logs go to standard output |
| Health | `GET /actuator/health` returns `{"status":"UP"}` when the app and its database are both fine. The image checks this itself every 15 seconds |
| Stopping | on `SIGTERM` it stops taking requests and finishes the ones it has, for up to 25 seconds. A stop grace period of **40 seconds** suits it, but the free instance type refuses the setting, so the platform's default applies there |
| Memory | fits 512 MB. The JVM reads the container's limit and takes 60 % of it as its heap |
| Database schema | Flyway migrates it on startup, inside the app. There is no separate migration step |
| Secrets in the image | none. Everything comes from the environment at startup |

The container **refuses to start** when a required setting is missing, and the log says which
one. It never starts half-configured:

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

Other settings are checked by the code that uses them and also stop the startup with a message
naming the variable: a signing key that is not base64 or shorter than 256 bits, an admin password
that breaks the password rules, `MAIL_ENABLED=true` without `MAIL_HOST`, `MAIL_FROM` or
`APP_BASE_URL`, and a demo password that is missing, weak, used twice, or the public default.

### The same image, locally

`docker compose --profile full up --build` runs this exact image against the local database and
mail server — see [DEVELOPMENT.md](DEVELOPMENT.md#the-whole-stack-in-docker). Use it to try a
change to the Dockerfile or to the `prod` profile before deploying. To rehearse what the hosting
platform does, give it a port of its own and no mail server:

```powershell
docker run --rm -p 18080:10000 -e PORT=10000 -e MAIL_ENABLED=false --cpus 0.1 --memory 512m ...
```
