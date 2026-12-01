# Development guide

This guide shows how to run the local infrastructure on Windows: the PostgreSQL database and Mailpit, a fake mail server that catches every email the app sends. The backend, AI service and frontend are added in later steps. Their instructions will be added here when they exist.

All commands are for **PowerShell**, run from the repository root (the folder that contains `docker-compose.yml`).

## What runs where

| Service | What it is | Port | URL / address |
|---|---|---|---|
| `postgres` | PostgreSQL 17 with the pgvector extension | 5432 | `localhost:5432`, database `helpdesk` |
| `mailpit` (SMTP) | Receives emails sent by the backend | 1025 | `localhost:1025` |
| `mailpit` (web UI) | Shows the caught emails in a browser | 8025 | http://localhost:8025 |

Later services and their ports:

| Service | Port | URL |
|---|---|---|
| Backend API | 8080 | http://localhost:8080 (Swagger: http://localhost:8080/swagger-ui.html) |
| AI service | 8000 | http://localhost:8000/docs |
| Frontend | 5173 | http://localhost:5173 |

## Prerequisites

1. **Git**: https://git-scm.com/download/win
2. **Docker Desktop** with the WSL 2 backend: https://docs.docker.com/desktop/setup/install/windows-install/
   After installing, start Docker Desktop and wait until it says *Engine running*.
3. Check that both work:

   ```powershell
   git --version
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

   `.env` holds your local settings and secrets. Git ignores it, so it never gets committed. The defaults in `.env.example` are enough to start the database and Mailpit. Fill in the secret values (`JWT_SECRET`, `AI_INTERNAL_TOKEN`, `GEMINI_API_KEY`, …) when the backend and AI service need them. The comments in the file explain each one.

   The infrastructure also starts **without** a `.env` file, because `docker-compose.yml` has the same safe defaults built in.

## Everyday commands

| I want to… | Command |
|---|---|
| Start everything (in the background) | `docker compose up -d` |
| See what is running and whether it is healthy | `docker compose ps` |
| Follow the logs of all services (Ctrl+C to stop following) | `docker compose logs -f` |
| See the logs of one service | `docker compose logs -f postgres` |
| Stop everything (**data is kept**) | `docker compose down` |
| Restart one service | `docker compose restart postgres` |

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

## Resetting the database

> ⚠️ **Warning: this deletes all local data** (every table, ticket and user in your local database). It cannot be undone. It only affects your local Docker volume, never a deployed database.

```powershell
docker compose down -v
docker compose up -d
```

`-v` also removes the named volume `helpdesk_pgdata`, where PostgreSQL keeps its files. On the next `up`, PostgreSQL starts with a fresh, empty database. Once the backend exists, it recreates the tables on startup (Flyway migrations).

Plain `docker compose down` (without `-v`) **keeps** your data.

Reset when the local data is in a bad state, or after you change `DB_NAME`, `DB_USERNAME` or `DB_PASSWORD` in `.env`. PostgreSQL reads those values only the first time it creates the database. Later changes are ignored until the volume is deleted.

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
