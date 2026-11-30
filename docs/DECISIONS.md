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
