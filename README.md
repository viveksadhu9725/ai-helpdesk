# AI Helpdesk

[![CI](https://github.com/viveksadhu9725/ai-helpdesk/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/viveksadhu9725/ai-helpdesk/actions/workflows/ci.yml?query=branch%3Amain)
![Java 21](https://img.shields.io/badge/Java-21-blue)
![Spring Boot 4.2](https://img.shields.io/badge/Spring%20Boot-4.2-brightgreen)
![PostgreSQL 17](https://img.shields.io/badge/PostgreSQL-17-336791)

A support-ticket system for one organization, such as a coaching institute, a college department or a shop. Customers raise tickets, agents answer them before a deadline, and admins see how well that works. Small teams often do this with a shared inbox or a chat group, where requests get lost and nobody knows what is late. I'm building the whole product step by step: the backend is finished and tested, and next come AI features that answer from the organization's own documents, and a web app.

## Live demo

**[ai-helpdesk-api-uuh4.onrender.com/swagger-ui.html](https://ai-helpdesk-api-uuh4.onrender.com/swagger-ui.html)** — the whole API, with examples you can run from the page. Start there.

Open **POST /api/v1/auth/login**, press *Try it out*, and sign in as either of these. Copy the `accessToken` from the answer, press the green **Authorize** button at the top, and paste it in; then every other endpoint works.

| Sign in as | Email | Password |
|---|---|---|
| **Agent** — sees every ticket, the reports and the history | `kavita.iyer@northbridge.example` | `agent-2026` |
| **Customer** — sees only their own tickets | `aarav.mehta@northbridge.example` | `customer-2026` |

Behind it is a fictional coaching institute with two months of history: 84 seeded tickets across 19 people, some answered in minutes, some late, some escalated. The agent sees them all; Aarav sees only his own, and other people's tickets come back as `404`, as if they did not exist. Raise a ticket, answer one, move it through the workflow — the demo data goes back to how it started every so often. The two passwords above cannot be changed: they belong to shared accounts, and one visitor changing one would lock everybody else out. Everything else is yours to play with.

> **The first request after a quiet spell takes about a minute and a half.** The free instance sleeps after 15 minutes without traffic, and waking it took **87.5 s** and **88.6 s** on the two times I measured it. Opening Swagger UI adds about 13 seconds more the first time, while the API document is built. After that, requests come back in well under half a second. Leave the tab loading rather than reloading it — reloading does not make it quicker, it only looks broken.

Every address ends in `.example`, a domain nobody can register, so nothing the demo does can reach a real inbox. Emails are switched off on the free plan anyway; notifications inside the app work exactly the same.

![Swagger UI showing the tickets of a demo customer](docs/images/swagger-tickets.jpg)

**Prefer to run it yourself?** [Three commands](#run-locally-in-3-commands), with the same demo data.

## Features

- [x] **Tickets** with numbers like `HD-1042`, categories, priorities, search, filters and paging
- [x] **A fixed workflow:** open → in progress → waiting on customer → resolved → closed, with assignment, reopening and escalation. Any other move is refused, with a message that says what is allowed
- [x] **Deadlines (SLA)** for the first answer and the solution, for each priority. A job finds missed ones every minute and raises the priority
- [x] **Conversation:** public comments, and internal notes that customers never see
- [x] **Complete history:** who changed what and when, saved in the same transaction as the change
- [x] **Notifications** in the app and by email, sent after the change is saved
- [x] **Reports:** volume, backlog, average and median response times, missed deadlines, work per agent
- [x] **Secure sign-in:** 15-minute JWT access tokens, rotating refresh tokens with theft detection, login rate limit, BCrypt
- [x] **Roles:** customer, agent and admin. Other people's tickets look as if they didn't exist
- [x] **Safe with many users at once:** nobody overwrites someone else's change, and the last admin can't be removed
- [x] **API docs** with working examples in Swagger UI, and the same error format everywhere
- [ ] AI features, MCP server and web app: see the [roadmap](#roadmap)

## Run locally in 3 commands

You need Java 21 and Docker. Clone the repository, then run these in its folder, in the same window:

**PowerShell**

```powershell
$b = New-Object byte[] 64; [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b); $env:JWT_SECRET = [Convert]::ToBase64String($b)
docker compose up -d --wait
backend\mvnw.cmd -f backend spring-boot:run "-Dspring-boot.run.profiles=dev,demo"
```

**bash**

```bash
export JWT_SECRET=$(openssl rand -base64 64 | tr -d '\r\n')
docker compose up -d --wait
./backend/mvnw -f backend spring-boot:run -Dspring-boot.run.profiles=dev,demo
```

The first command creates the key that signs the access tokens; there is no default for it on purpose. The last one downloads everything on the first run, so give it a few minutes. When the log says `Created the demo data`, open http://localhost:8080/swagger-ui.html.

For your own setup with a `.env` file, see the [development guide](docs/DEVELOPMENT.md).

### Or with Docker only, no Java installed

The backend also runs as a container, so one command brings up the database, the mail server and the API. Nothing but Docker is needed.

**PowerShell**

```powershell
Copy-Item .env.example .env
$b = New-Object byte[] 64; [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b); $env:JWT_SECRET = [Convert]::ToBase64String($b)
$env:BACKEND_PROFILES = "prod,demo"; $env:DEMO_AGENT_PASSWORD = "agent-2026"; $env:DEMO_CUSTOMER_PASSWORD = "customer-2026"
$env:DEMO_ADMIN_PASSWORD = "demo-admin-9" + [guid]::NewGuid().ToString("N").Substring(0, 12)
docker compose --profile full up --build
```

**bash**

```bash
cp .env.example .env
export JWT_SECRET=$(openssl rand -base64 64 | tr -d '\r\n')
export BACKEND_PROFILES="prod,demo" DEMO_AGENT_PASSWORD="agent-2026" DEMO_CUSTOMER_PASSWORD="customer-2026"
export DEMO_ADMIN_PASSWORD="demo-admin-9$(openssl rand -hex 8)"
docker compose --profile full up --build
```

The first build takes a few minutes. When the log says `Created the demo data`, open http://localhost:8080/swagger-ui.html and sign in as the customer or the agent below. `Ctrl+C` stops it; `docker compose down -v` removes everything, data included.

The demo admin gets a random password here, because it is not needed for the tour and a password printed in a README is a password everybody knows. To get an admin account of your own, add `ADMIN_EMAIL` and an `ADMIN_PASSWORD` you choose: see the [deployment guide](docs/DEPLOYMENT.md#appendix-every-setting).

The image is built from [`backend/Dockerfile`](backend/Dockerfile): a Java 21 runtime pinned to its digest, the application in four cached layers, and a user that is not root. Plain `docker compose up -d` still starts only the database and the mail server, which is what the Maven wrapper above expects.

## Try the demo data

The `demo` profile fills an empty database with two months in the life of the fictional *Northbridge Coaching Institute*: 15 customers, 3 agents and 84 tickets, from a missing fee receipt to a stuck lift.

| Sign in as | Email | Password |
|---|---|---|
| Customer | `aarav.mehta@northbridge.example` | `customer-2026` |
| Agent | `kavita.iyer@northbridge.example` | `agent-2026` |

1. In Swagger UI, open `POST /api/v1/auth/login`, click **Try it out** and **Execute**. Both accounts are already filled in as examples.
2. Copy the `accessToken`, click **Authorize** at the top and paste it.
3. As the customer, list your tickets. Then sign in as the agent and look at all of them, the history of a ticket or `GET /api/v1/reports/summary`.

Emails are caught by Mailpit at http://localhost:8025. Prefer the command line? There is a [walkthrough with curl and PowerShell](docs/API.md#getting-started-with-the-api).

![The start page of Swagger UI](docs/images/swagger-overview.png)

## Architecture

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
  ai --> llm["Gemini or Ollama"]
  classDef planned stroke-dasharray: 5 5
```

Dashed boxes are planned. The backend owns every business rule and the whole database schema. The AI service runs, shares that database and can talk to a language model, and the backend has the one client it talks to it through - with the secret, the correlation id, a timeout and a single answer for every way the call can fail. The features that use a model come next.

### The data

```mermaid
erDiagram
  users ||--o{ tickets : "raises"
  users |o--o{ tickets : "works on"
  categories |o--o{ tickets : "groups"
  tickets ||--o{ ticket_comments : "has"
  tickets ||--o{ ticket_events : "has history"
  tickets |o--o{ tickets : "duplicate of"
  users ||--o{ notifications : "gets"
  tickets |o--o{ notifications : "is about"
  users ||--o{ refresh_tokens : "is signed in with"

  users {
    bigint id PK
    varchar email UK
    varchar role "CUSTOMER, AGENT, ADMIN"
    boolean active
  }
  tickets {
    bigint id PK
    varchar number UK "HD-1042"
    varchar status "OPEN to CLOSED"
    varchar priority "LOW to URGENT"
    timestamptz resolution_due_at "from the SLA policy"
    bigint version "optimistic locking"
  }
  ticket_comments {
    bigint id PK
    varchar body
    boolean internal "hidden from customers"
  }
  ticket_events {
    bigint id PK
    varchar type
    varchar old_value
    varchar new_value
  }
  categories {
    bigint id PK
    varchar name UK
  }
  notifications {
    bigint id PK
    varchar type
    timestamptz read_at
  }
  refresh_tokens {
    bigint id PK
    uuid family_id "one login"
    timestamptz expires_at
  }
```

The main columns only. A ticket keeps its own deadlines rather than pointing at an SLA policy, so changing a policy never moves the deadlines of tickets that already exist. Every change to a ticket writes a row in `ticket_events` in the same transaction as the change itself, so there is no change without its history.

[`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) follows a request through the code and shows the full data model, the background jobs and the limits I accepted.

## Tech stack

| Area | In use | Planned |
|---|---|---|
| Backend | Java 21, Spring Boot 4.2 (Web MVC, Security 7, Data JPA, Mail), Hibernate 7.4, Flyway, springdoc-openapi 3.2 | Spring AI 2.1 (MCP server) |
| Database | PostgreSQL 17 | pgvector 0.8 (installed, not used yet) |
| AI service | Python 3.12, FastAPI, Pydantic 2, psycopg 3, uv, `google-genai`, Ollama's HTTP API | |
| Frontend | | React, TypeScript, Vite, Tailwind CSS, TanStack Query |
| Tests | JUnit, Mockito, AssertJ, Testcontainers, pytest, ruff | Vitest, WireMock |
| Delivery | Docker Compose, GitHub Actions | Render, Neon |

## Tests

**More than 1,450 tests, 98 % of the lines and 91 % of the branches covered** (JaCoCo, December 2026). They run on every pull request. Many of them call the real API against a real PostgreSQL in Docker, also for things that are hard to get right: two people changing one ticket at the same moment, a stolen refresh token, a mail server that is down.

```powershell
cd backend
.\mvnw.cmd -B verify   # needs Docker
```

The AI service has its own suite, run by the same pipeline:

```powershell
cd ai-service
uv run pytest        # needs Docker for the tests that start PostgreSQL
```

Every one of them runs against a scripted model provider, so no test needs an API key, a network or a quota - and the tests of the two real providers hand their SDK and HTTP client a transport that answers from the test file, which means they check the request that would actually have gone out. Whether a key, a model name and a quota really work is a separate script you run on purpose: `uv run python scripts/smoke_llm.py`.

## Roadmap

My plan, in this order:

1. **First release:** a Docker image, a public demo, version 0.1.0
2. **AI assistant for agents and customers**
   - suggest a category and priority for new tickets
   - draft replies from the organization's documents, with the source of every statement (RAG). An admin can already upload a policy document and have it split and embedded; searching it is the next step. The [documents the demo is filled with](samples/kb/README.md) are there to try it on
   - find duplicates and summarize long conversations
   - a chat that looks up and creates tickets for customers, with their own permissions
3. **MCP server,** so any MCP client can work with tickets
4. **Web app** in React for customers, agents and admins
5. **Version 1.0** with a first real organization

The details are in the [milestones](https://github.com/viveksadhu9725/ai-helpdesk/milestones). Every task is an issue with its own branch and pull request.

## Documentation

| Document | What is in it |
|---|---|
| [Architecture](docs/ARCHITECTURE.md) | diagrams, a request from start to end, data model, known limits |
| [API](docs/API.md) | every endpoint with roles, rules and errors, and a walkthrough |
| [Development guide](docs/DEVELOPMENT.md) | setup on Windows, settings, demo data, Docker, tests, common problems |
| [Deployment guide](docs/DEPLOYMENT.md) | putting it on the internet step by step: the database, the web service, the first deploy, a smoke test, every setting |
| [Decisions](docs/DECISIONS.md) | why things are the way they are, with the alternatives |
| [Changelog](CHANGELOG.md) | what changed |

## License

[MIT](LICENSE) © 2026 Vivek Sadhu
