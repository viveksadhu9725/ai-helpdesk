# AI Helpdesk

[![CI](https://github.com/viveksadhu9725/ai-helpdesk/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/viveksadhu9725/ai-helpdesk/actions/workflows/ci.yml?query=branch%3Amain)

A support-ticket system with SLA workflows and AI built in: RAG replies with citations, an AI assistant that can act on tickets, and an MCP server.

> 🚧 **In active development.** Not usable yet. Follow progress on the [milestones page](https://github.com/viveksadhu9725/ai-helpdesk/milestones).

## What it does

AI Helpdesk is a support-ticket system for one organization, such as a college department, coaching institute, shop or NGO.

- **Customers** raise tickets, follow their status and confirm when they're resolved.
- **Agents** work a queue, resolve tickets within SLA deadlines and see reports.
- **Admins** configure categories, SLA policies, the knowledge base and users, and see reports.

AI helps on both sides. It classifies new tickets, drafts replies from the organization's own documents (with citations), finds duplicates, summarizes long threads, and runs a chat assistant that can look up and create tickets for customers. Its tools are also exposed to any AI agent through an MCP server.

## Planned features

### Core helpdesk
- [x] Sign-up and login with JWT access tokens and rotating refresh tokens
- [x] Roles (customer, agent, admin) and user administration: admins list, create, promote, demote and disable users; the last active admin is protected
- [x] Users can change their own password; other sessions end
- [x] Admin-managed ticket categories, SLA targets per priority and app settings
- [x] Tickets with numbers like `HD-1042`, categories and priorities
- [x] Fixed status workflow (open → in progress → waiting on customer → resolved → closed) with assignment, reopening and customer escalation
- [x] Public comments and internal notes
- [x] Agent queue with filters, search, sorting and pagination
- [x] SLA deadlines per priority: missed ones are marked and escalated automatically, and resolved tickets close themselves after some days
- [x] In-app and email notifications
- [x] Audit trail for every ticket
- [x] Reports: volume, response and resolution times, breach rate, agent workload

### AI
- [ ] Automatic category and priority suggestions
- [ ] Knowledge base from PDF / TXT / MD documents
- [ ] Suggested replies grounded in the knowledge base, with citations (RAG)
- [ ] Duplicate ticket detection with embeddings
- [ ] Thread summaries
- [ ] Customer chat assistant that can look up, create and escalate tickets (tool calling)
- [ ] MCP server so any MCP client (desktop apps, IDEs) can work with tickets
- [ ] Swappable LLM provider: Gemini, Ollama or a deterministic fake for tests

### Platform
- [x] OpenAPI docs with Swagger UI
- [ ] React web app for customers, agents and admins
- [ ] Docker images and docker compose for local development
- [x] CI on GitHub Actions
- [ ] Live deployment

## Tech stack

| Area | Choice |
|---|---|
| Backend | Java 21, Spring Boot 4.2 (Web MVC, Security, Data JPA, Validation, Mail, Actuator), Flyway, springdoc-openapi 3.2 |
| MCP | Spring AI 2.1 MCP server |
| Database | PostgreSQL 17 + pgvector 0.8 |
| AI service | Python 3.12, FastAPI, Pydantic v2, psycopg 3, Gemini (`google-genai`) / Ollama |
| Frontend | React, TypeScript, Vite, Tailwind CSS, React Router, TanStack Query, Recharts |
| Testing | JUnit 5, Mockito, AssertJ, Testcontainers, WireMock, pytest, Vitest |
| Delivery | Docker, docker compose, GitHub Actions, Render, Neon |

## Architecture

```mermaid
flowchart LR
  U[Browser: React SPA] -->|HTTPS /api/v1, same origin| B[backend: Spring Boot 4<br/>REST + MCP + serves SPA]
  C[MCP client<br/>desktop app / IDE] -->|HTTP /mcp + API token| B
  B -->|JDBC, Flyway owns ALL schemas| P[(PostgreSQL 17 + pgvector)]
  B -->|REST + X-Internal-Token| A[ai-service: FastAPI]
  A -->|SQL: schema ai| P
  A -->|LLM + embeddings| L[Gemini API / Ollama]
  A -->|agent tools: REST with the user's JWT| B
  B -->|SMTP| M[Mailpit local / SMTP prod]
```

The Spring Boot backend owns all business rules and the whole database schema. The Python AI service is internal and stateless. When the AI assistant acts for a user, it calls the backend with that user's own token, so Java enforces every permission.

## Run locally

### Dev infrastructure

You need Docker Desktop. From the repository root:

```powershell
Copy-Item .env.example .env   # optional: the defaults work without it
docker compose up -d          # PostgreSQL 17 + pgvector on :5432, Mailpit on :1025 / :8025
docker compose ps             # wait until both show (healthy)
```

Caught emails show up at http://localhost:8025. Stop with `docker compose down` (data is kept).

### Backend

You need Java 21. With the infrastructure running:

```powershell
cd backend
.\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=dev"   # API on http://localhost:8080
.\mvnw.cmd -B verify                                         # all tests (needs Docker for Testcontainers)
```

Health check: http://localhost:8080/actuator/health. API docs: http://localhost:8080/swagger-ui.html.

Before the first start, put a generated `JWT_SECRET` in `.env` (the backend refuses to start without one, see [`docs/DEVELOPMENT.md`](docs/DEVELOPMENT.md#jwt-secret)). Set `ADMIN_EMAIL` and `ADMIN_PASSWORD` too: the backend then creates the first admin account (details in [`docs/DEVELOPMENT.md`](docs/DEVELOPMENT.md#first-admin-account)).

How to sign up, log in and call the API with a token: [`docs/API.md`](docs/API.md#authentication).

The full guide, including profiles, how `.env` is loaded, how to reset the database and how to fix common problems, is in [`docs/DEVELOPMENT.md`](docs/DEVELOPMENT.md).

## Roadmap

Work is split into [milestones](https://github.com/viveksadhu9725/ai-helpdesk/milestones), each made of small tasks (H-001 … H-040):

| Milestone | Goal |
|---|---|
| M0: Bootstrap | Repo, local infrastructure, backend skeleton, CI |
| M1: Auth and users | Registration, login, refresh tokens, user admin |
| M2: Tickets | Tickets, search, status workflow, comments, audit trail |
| M3: SLA, notifications, reports | SLA engine, notifications, reports |
| M4: Ship the MVP | Demo data, containers, first deployment, v0.1.0 |
| M5: AI foundation | AI service, LLM providers, backend AI client |
| M6: AI features | Classification, knowledge base, RAG replies, duplicates, summaries, assistant, MCP |
| M7: Frontend | React app for all three roles |
| M8: Production and real users | Full deployment, pilot organization, v1.0.0 |

Each task is a GitHub issue, built on its own branch and merged through a pull request. Track progress on the [milestones page](https://github.com/viveksadhu9725/ai-helpdesk/milestones) and the [issues](https://github.com/viveksadhu9725/ai-helpdesk/issues). Technical decisions and their trade-offs are recorded in [`docs/DECISIONS.md`](docs/DECISIONS.md).

## License

[MIT](LICENSE) © 2026 Vivek Sadhu
