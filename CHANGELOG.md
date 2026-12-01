# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Added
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

### Changed
- The PostgreSQL image is pinned to `pgvector/pgvector:0.8.7-pg17` instead of the moving `pg17` tag.
- The backend runs on Spring Boot 4.2 (4.2.0, up from 4.0.10) with springdoc-openapi 3.2.1 (up from 3.0.3). No change in API behaviour.
- Dependabot no longer proposes new Spring Boot minor or major lines; those upgrades are planned by hand. Patch releases still arrive automatically.
- `.env.example` leaves `ADMIN_PASSWORD` empty, so no shared default admin password exists.
