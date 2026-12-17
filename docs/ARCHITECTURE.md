# Architecture

How AI Helpdesk is put together, and what I left out on purpose. The reasons behind single choices are in [`DECISIONS.md`](DECISIONS.md); numbers like D43 point there.

## The whole picture

```mermaid
flowchart LR
  browser["Browser<br/>React app"]:::planned -->|"HTTPS /api/v1"| backend
  swagger["Swagger UI, curl,<br/>any HTTP client"] -->|"HTTPS /api/v1"| backend
  mcp["MCP client<br/>desktop app or IDE"]:::planned -->|"/mcp + API token"| backend
  backend["Backend<br/>Spring Boot 4.2, Java 21"] -->|"JDBC"| db[("PostgreSQL 17<br/>+ pgvector")]
  backend -->|"SMTP"| mail["Mail server<br/>(Mailpit locally)"]
  backend -->|"REST + internal token"| ai["AI service<br/>FastAPI, Python 3.12"]
  ai -->|"schema ai"| db
  ai -->|"tools, with the user's own token"| backend
  ai --> llm["Gemini or Ollama"]:::planned
  classDef planned stroke-dasharray: 5 5
```

Solid boxes exist today, dashed ones are the next steps.

- **The backend owns all business rules and the whole database schema.** Every migration is a Flyway file in `backend/`, also for the tables the AI service will use.
- **The AI service is internal and replaceable.** It answers only to a caller holding the secret it shares with the backend, and the helpdesk keeps working without it. When the assistant acts for a customer, it calls the normal API with that customer's token, so it can never do more than they can. It runs today and can talk to a language model, and the backend now has the one client it talks to it through; the features that use a model come next.
- **Which language model is a setting, not a design decision.** Everything above the provider layer is written against one protocol - write me something, write me something and tell me which tool to call, turn this text into numbers - and `LLM_PROVIDER` chooses Gemini, a model running on the developer's own machine through Ollama, or a scripted one that reaches nothing. The scripted provider is what the whole test suite runs against, which is why no test needs a key, a network or a quota.

### Talking to a language model

```mermaid
flowchart LR
  feature["A feature<br/>classify, reply, chat"] --> recorded["RecordedProvider<br/>times it, 20 s / 10 s deadline"]
  recorded --> protocol{{"LLMProvider<br/>generate · tools · embed"}}
  recorded -->|"one row per call"| calls[("ai.llm_calls")]
  protocol --> gemini["GeminiProvider<br/>google-genai SDK"]
  protocol --> ollama["OllamaProvider<br/>/api/chat, /api/embed"]
  protocol --> fake["FakeProvider<br/>scripted, used by the tests"]
```

A feature never holds a provider directly. It is handed a `RecordedProvider` bound to its own feature name, so a call it does not record is a call it cannot make, and the deadline is applied in one place rather than in three providers. Three rules are kept here rather than in each provider, because a rule each provider keeps its own way is not a rule:

| Promise | Why it lives in one place |
|---|---|
| An embedding is always 768 numbers of unit length | That is the width of the `vector` columns. Gemini answers with 3072 unless asked otherwise and is truncated; a vector that comes back **shorter** is refused rather than padded, because 768 numbers that are not an embedding would be accepted by the database and quietly spoil every search afterwards |
| Every failure is one of three typed errors - a timeout, a refusal, a transport failure | The edge of the service has one thing to catch, and answers `503 {"code":"AI_UNAVAILABLE"}` through a handler registered once for the whole service, so no route can forget it |
| Every call writes exactly one `ai.llm_calls` row, failures included | It is how the service can be asked afterwards what it did. Writing the row can never break the call it records: a failed write is logged and the answer returned anyway |

Prompts are files, `app/prompts/<feature>_v<N>.md`, and changing one means adding a new file rather than editing an old one: the version is recorded against every call, so a row from last week has to still mean what it said. `GET /v1/meta` reads the newest version of each straight off the folder.

### The backend's side of the line

```mermaid
flowchart LR
  feature["A feature<br/>classify, reply, summary"] --> limiter["AiRateLimiter<br/>per user, in memory"]
  limiter --> client["AiClient<br/>RestClient, 25 s"]
  client -->|"X-Internal-Token<br/>X-Correlation-Id"| ai["AI service"]
  client -->|"every failure"| error["AiUnavailableException<br/>503 AI_UNAVAILABLE"]
```

`AiClient` is the only way the backend talks to the AI service, and that is the point of it: three
things have to be true of every single call, and a feature holding a client of its own would get one
of them wrong eventually.

| Promise | Why it lives in the client |
|---|---|
| The shared secret and the correlation id travel with every call | The secret is added by a request initializer rather than by each method, so a call that forgets it cannot be written. The correlation id has to be read at the moment of the call, not when the client was built - it is different for every request, and it is what lets one request be followed through both services' logs with a single word |
| Nothing is held for longer than 25 seconds | And 25 is deliberately **longer** than the AI service's own 20-second generation deadline. Whoever gives up first is the one who explains what happened: let the service hit its own deadline and it answers 503, records which model stalled in `ai.llm_calls`, and stops. Cut the socket from here first and the backend sees only a dead socket while the service carries on working for an answer nobody awaits. That is why it is a constant and not a setting |
| Every failure is one `AiUnavailableException` → `503 AI_UNAVAILABLE` | A connect failure, a timeout, a 5xx, a wrong token, any other 4xx and a body that will not parse are all the same question for the caller: carry on without the AI, or try later. The differences go to the log, with the cause attached. The caller is told none of it - not the address, not a class name, not a line of a stack |

Two more rules that are easier to keep here than to remember elsewhere:

- **Nothing sent to the AI service is logged.** A request body is somebody's ticket - their name, their
  problem, sometimes an invoice number - and a client that logged what it posted would copy all of it
  into a log that has no business keeping it. The path, the kind of failure and the correlation id
  are logged; the secret is logged nowhere, in any form, and a test drives the client through every
  failure and reads back everything written to prove it.
- **With `AI_ENABLED=false` there is no client object at all,** so "no HTTP call is attempted" is a
  fact rather than a promise. Calling it anyway throws `AiDisabledException`, an
  `IllegalStateException` answered as a plain 500 - a mistake in this codebase, not an outage, and
  deliberately not dressed up as one (D101).

`AiRateLimiter` caps how much AI work one account may ask for: 20 requests a minute per user by
default, configurable, in the same fixed-window shape as the login limit. It is keyed on the
authenticated user id rather than on the client address, because the address this platform gives the
backend is not reliably the visitor's (D76) and a user id comes from a token the backend verified
itself. Its state is in memory, so like the login limit it is **per instance and lost on restart** -
one instance today, and a second one would double the allowance.

It caps what a *user* asks for, so work the application starts by itself does not go through it: the
classification below has no user behind it, and charging it to the customer who created the ticket
would refuse them the AI assistant later because of work they never asked for (D107).

### How a ticket gets classified, without anybody asking

```mermaid
sequenceDiagram
  autonumber
  participant Request as POST /api/v1/tickets
  participant Listener as TicketClassificationListener
  participant Worker as TicketClassifier (ai- pool)
  participant Service as TicketClassificationService
  participant AI as AI service
  Request->>Request: create the ticket, commit
  Request-->>Listener: TicketAction, AFTER_COMMIT
  Listener->>Worker: classify(ticketId)
  Note over Request: the response has already gone back
  Worker->>Service: startClassifying(id)
  Service-->>Worker: title + description (status PENDING, committed)
  Worker->>AI: POST /v1/classify
  AI-->>Worker: category, priority, confidence
  Worker->>Service: store(...) or markFailed(id)
```

Three things are worth knowing about this shape:

- **It is three transactions, and the HTTP call is in none of them.** `PENDING` is committed *before*
  the call goes out, so a crash in the middle of a 25-second call leaves a ticket that says the AI
  was asked, instead of one indistinguishable from a ticket nobody ever asked about. And a connection
  held for 25 seconds is a connection out of a pool of ten (D104).
- **A loop is made impossible twice over.** Applying a confident suggestion changes the ticket, and a
  changed ticket announces itself exactly as any other does. The listener acts only on a ticket that
  was *created*, and `Ticket.startClassifying()` refuses unless the status is still `NONE`. Either
  brake alone would do; both are there because a loop here spends money.
- **Nothing it writes is a change somebody made.** The suggestion columns are excluded from optimistic
  locking, so an agent editing the ticket at that moment is never told their save lost a race against
  a robot. The version is still checked, so the suggestion is the one that loses: it is dropped with a
  warning, because the agent knows more than the model (D105).

## A request from start to end

An agent resolves a ticket: `POST /api/v1/tickets/1042/status` with `{"status": "RESOLVED", "note": "..."}`.

```mermaid
sequenceDiagram
  autonumber
  actor Agent
  participant Security as Security filter
  participant Controller as TicketController
  participant Service as TicketService
  participant DB as PostgreSQL
  participant Notifier as TicketNotifier
  actor Customer
  Agent->>Security: request with access token
  Security->>Security: check signature and expiry
  Security->>Controller: user id
  Controller->>Controller: validate the body
  Controller->>Service: changeStatus(userId, ticketId, request)
  rect rgba(128, 128, 128, 0.15)
    note over Service,DB: one transaction
    Service->>DB: load the user and their current role
    Service->>DB: load the ticket
    Service->>Service: is this move allowed? (TicketStateMachine)
    Service->>DB: update ticket, where version = the one that was read
    Service->>DB: insert comment and history
  end
  Service-->>Agent: 200 with the changed ticket
  Service--)Notifier: after the commit, on another thread
  Notifier->>DB: save notifications
  Notifier--)Customer: email, if emails are on
```

- **Controller:** checks the form of the request and nothing else. Wrong input is a `400` with a list of fields.
- **Service:** owns the transaction and decides who may do what. It reads the role from the database, not from the token, so somebody who lost a role a minute ago can't use it any more (D33).
- **Two people at once:** the update only works with the version that was read. The second one gets a `409` instead of overwriting the first.
- **Errors:** services throw exceptions like `NotFoundException`; `GlobalExceptionHandler` turns all of them into the same JSON with a `code` (D3).

## Modules

One deployable application, with one package for each feature. A feature has its own controller, service, repository, entity and DTOs.

```mermaid
flowchart TD
  demo --> ticket
  notification --> ticket
  report --> ticket
  ticket --> category
  ticket --> sla
  ticket --> settings
  ticket --> user
  category --> user
  sla --> user
  settings --> user
  auth --> user
```

| Package | What is in it |
|---|---|
| `auth` | sign-up, login, access tokens, refresh tokens, login rate limit |
| `user` | accounts and roles, user administration, the first admin |
| `category`, `sla`, `settings` | what an admin configures |
| `ticket` | tickets, workflow, comments, history, the jobs for deadlines and auto-closing |
| `notification` | notifications and emails. Listens to ticket events; `ticket` doesn't know about it |
| `report` | numbers for agents and admins, counted with SQL |
| `demo` | the demo data, only in the `demo` profile |
| `ai` | the client for the AI service, its settings, and the per-user limit on AI work |
| `common` | errors, security, paging, time, OpenAPI |

The arrows are the main dependencies; all packages use `common`. Two go the other way as small exceptions: a disabled user's sessions are ended through `auth`, and deleting a category asks whether tickets use it, through an interface.

## Data model

```mermaid
erDiagram
  users ||--o{ tickets : "raises (customer)"
  users |o--o{ tickets : "works on (assignee)"
  categories |o--o{ tickets : groups
  tickets ||--o{ ticket_comments : has
  tickets ||--o{ ticket_events : "has history"
  tickets |o--o{ tickets : "duplicate of"
  users |o--o{ ticket_comments : writes
  users |o--o{ ticket_events : causes
  users ||--o{ notifications : gets
  tickets |o--o{ notifications : "is about"
  users ||--o{ refresh_tokens : "is signed in with"
  users |o--o{ app_settings : "changed last"

  users {
    bigint id PK
    varchar email UK "lower case"
    varchar password_hash "BCrypt"
    varchar full_name
    varchar role "CUSTOMER, AGENT, ADMIN"
    boolean active
  }
  tickets {
    bigint id PK
    varchar number UK "HD-1042, from the id"
    varchar title
    varchar status "OPEN to CLOSED"
    varchar priority "LOW to URGENT"
    bigint category_id FK
    bigint customer_id FK
    bigint assignee_id FK
    timestamptz first_response_due_at
    timestamptz resolution_due_at
    timestamptz first_responded_at
    timestamptz resolved_at
    timestamptz closed_at
    boolean first_response_breached
    boolean resolution_breached
    timestamptz escalated_at
    bigint version "optimistic locking"
  }
  ticket_comments {
    bigint id PK
    bigint ticket_id FK
    bigint author_id FK "null for the system"
    varchar body
    boolean internal "hidden from customers"
    varchar source "HUMAN, SYSTEM, AI_ASSISTED"
  }
  ticket_events {
    bigint id PK
    bigint ticket_id FK
    bigint actor_id FK "null for the system"
    varchar type
    varchar old_value
    varchar new_value
  }
  categories {
    bigint id PK
    varchar name UK
    boolean active
  }
  sla_policies {
    varchar priority PK
    int first_response_minutes
    int resolution_minutes
  }
  notifications {
    bigint id PK
    bigint user_id FK
    bigint ticket_id FK
    varchar type
    timestamptz read_at
  }
  refresh_tokens {
    bigint id PK
    bigint user_id FK
    varchar token_hash "SHA-256"
    uuid family_id "one login"
    timestamptz expires_at
  }
  app_settings {
    varchar key PK
    varchar value
    bigint updated_by FK
  }
```

Only the most important columns are shown. `sla_policies` has no foreign key: a ticket copies its deadlines when it is created or gets another priority, so a changed policy doesn't move the deadlines of old tickets.

The database checks the rules that must never be broken, even if the Java code has a bug: known statuses and roles, lower-case emails, no internal comment by a customer, no time before the ticket was created (D62).

## Transactions, events and jobs

| What | When it runs | If it fails |
|---|---|---|
| The change itself | in the transaction of the service method | nothing is saved |
| History (`ticket_events`) | in the same transaction, when Hibernate writes the ticket | nothing is saved, the change included. There is no change without its history |
| Notifications | after the commit, on another thread | logged, not tried again. The change stays |
| Emails | after the notification is saved, on a thread of their own, so a slow mail server holds up nothing | tried again, then logged. The notification stays |
| Missed deadlines | every minute | each ticket has its own transaction; the next run tries again |
| Closing resolved tickets | every hour at :10 | the same |
| Deleting old refresh tokens | every night | the next night deletes them |

All times come from one `Clock` that tests can set, so a test can wait three days in a millisecond.

## Known limits, and how I would lift them

I wanted something one person can run and explain. These are the corners I cut knowingly:

| Today | What it costs | Later |
|---|---|---|
| **One instance.** The login rate limit and the per-user AI limit are both in memory, and the jobs run in every instance | With two instances both limits would be twice as high, and both instances would look for the same tickets (a row lock keeps them from changing one twice) | Rate limits in Redis or PostgreSQL, a lock for the jobs (ShedLock) |
| **No outbox.** Notifications are created after the commit | If the app stops in exactly that moment, a notification is lost. The history still has the change | Write an outbox row in the same transaction and let a job send it |
| **UTC days in the trend report** | A ticket from 4 in the morning in India counts for the day before (D60) | A time zone parameter |
| **SLA time runs around the clock** | A ticket from Saturday evening can be late on Sunday | Business hours and holidays in `SlaCalculator` |
| **Reports are counted live** | About 350 ms with 200,000 tickets (D61) | More indexes, then totals per day |
| **Search with `LIKE` and trigram indexes** | No word forms: "payment" doesn't find "paid" | Full-text search, or the embeddings that come with the AI service |
| **An access token is valid for up to 15 minutes** after an account was disabled | Every service checks the account again, so it can't do anything with tickets or settings | Good enough; a deny list if it ever matters |
| **One organization per installation** | Two institutes need two deployments | A tenant id on every table. A big change, so only with a real need |
| **The demo data gets older** | It is written relative to the first start; after some days open tickets are overdue and resolved ones closed (D63) | Reset the demo database every night |
