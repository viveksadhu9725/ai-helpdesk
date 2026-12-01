# API reference

The backend serves a JSON REST API under `/api/v1`. This file explains how to use it; the full, always-current list of operations and schemas is the OpenAPI document:

- Swagger UI: http://localhost:8080/swagger-ui.html
- OpenAPI JSON: http://localhost:8080/v3/api-docs

Times are ISO-8601 in UTC.

## Errors

Every error is an [RFC 9457](https://www.rfc-editor.org/rfc/rfc9457) problem detail (`Content-Type: application/problem+json`) with an extra `code` that clients can rely on:

```json
{
  "status": 401,
  "title": "Unauthorized",
  "detail": "Invalid email or password",
  "code": "UNAUTHORIZED"
}
```

Validation errors (`400 VALIDATION_FAILED`) also list each problem:

```json
{
  "status": 400,
  "title": "Bad Request",
  "detail": "Request validation failed.",
  "code": "VALIDATION_FAILED",
  "errors": [
    { "field": "email", "message": "Email must be a valid email address." },
    { "field": "password", "message": "Password must contain at least one digit." }
  ]
}
```

| HTTP | `code` | Meaning |
|---|---|---|
| 400 | `VALIDATION_FAILED` | A field is missing or invalid, or the body is not valid JSON |
| 401 | `UNAUTHORIZED` | No valid access token, or wrong email / password |
| 403 | `FORBIDDEN` | Signed in, but not allowed (role), or the account is disabled |
| 404 | `NOT_FOUND` | No such resource |
| 409 | `CONFLICT` | Clashes with existing data, for example an email that is already registered |
| 429 | `RATE_LIMITED` | Too many requests; wait the number of seconds in the `Retry-After` header |
| 500 | `INTERNAL_ERROR` | A bug on our side; the details are only in the server log |

## Authentication

The API is stateless. Every protected request carries a short-lived **access token** (a JWT) in the `Authorization` header:

```
Authorization: Bearer <accessToken>
```

- You get a token from **sign-up** or **login**. It is valid for **15 minutes** (`expiresIn` = 900 seconds, set by `JWT_ACCESS_TTL`).
- When it expires, log in again. (Refresh tokens, which renew it without a password, are planned next.)
- Public without a token: `POST /api/v1/auth/register`, `POST /api/v1/auth/login`, `GET /actuator/health`, `GET /actuator/info`, the OpenAPI JSON and Swagger UI. **Everything else needs a token**, including unknown paths, which answer `401` instead of `404` to anonymous callers.
- Sign-up and login ignore any `Authorization` header, so a client that still sends an expired token can always get a new one.

### POST /api/v1/auth/register

Creates a **customer** account and signs it in. Agents and admins are never created here.

Request:

```json
{
  "email": "asha@example.com",
  "password": "Secret-pass-2026",
  "fullName": "Asha Rao"
}
```

| Field | Rules |
|---|---|
| `email` | required, a valid address, at most 254 characters. Stored trimmed and lowercase, so `Asha@Example.com` and `asha@example.com` are the same account. |
| `password` | required, 8 to 72 characters (at most 72 bytes in UTF-8), at least one letter and one digit |
| `fullName` | required, 1 to 100 characters after trimming surrounding spaces |

Response `201 Created`:

```json
{
  "accessToken": "eyJ0eXAiOiJKV1QiLCJhbGciOiJIUzI1NiJ9...",
  "tokenType": "Bearer",
  "expiresIn": 900,
  "user": {
    "id": 42,
    "email": "asha@example.com",
    "fullName": "Asha Rao",
    "role": "CUSTOMER"
  }
}
```

Errors: `400 VALIDATION_FAILED` (with `errors`), `409 CONFLICT` "An account with this email already exists".

### POST /api/v1/auth/login

Request:

```json
{
  "email": "asha@example.com",
  "password": "Secret-pass-2026"
}
```

Response `200 OK`: the same body as sign-up.

| Situation | Answer |
|---|---|
| Unknown email **or** wrong password | `401 UNAUTHORIZED` "Invalid email or password". Both cases get the same message and take about the same time, so the answer never reveals which emails have an account. |
| Right password, but the account is disabled | `403 FORBIDDEN` "This account is disabled" |
| More than 5 attempts in one minute for the same client address and email | `429 RATE_LIMITED` with a `Retry-After` header (seconds). Every attempt counts, successful or not. |
| Missing fields | `400 VALIDATION_FAILED` |

### GET /api/v1/auth/me

Returns the signed-in user, loaded fresh from the database.

Response `200 OK`:

```json
{
  "id": 42,
  "email": "asha@example.com",
  "fullName": "Asha Rao",
  "role": "CUSTOMER"
}
```

Errors: `401 UNAUTHORIZED` when the token is missing, malformed, expired, signed with another key or algorithm, or when the account no longer exists or was disabled.

### What a rejected token looks like

```
HTTP/1.1 401
WWW-Authenticate: Bearer error="invalid_token"
Content-Type: application/problem+json

{"status":401,"title":"Unauthorized","detail":"The access token is invalid or has expired.","code":"UNAUTHORIZED"}
```

Without any token the header is just `WWW-Authenticate: Bearer` and the detail is "Authentication is required to access this resource."

### The access token

A JWT signed with HMAC-SHA256 (`HS256`) using the server's `JWT_SECRET`. Its claims:

| Claim | Value |
|---|---|
| `sub` | the user id |
| `email` | the user's email |
| `role` | `CUSTOMER`, `AGENT` or `ADMIN` |
| `iss` | `helpdesk` |
| `iat` / `exp` | issue and expiry time (15 minutes later) |

The server only accepts tokens signed with `HS256` and its own key, from issuer `helpdesk`, with a subject and an expiry. Clients should treat the token as opaque: send it, don't parse it. The role inside it is the role at login time; a role change applies from the next login.
