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
| 401 | `UNAUTHORIZED` | No valid access token, wrong email / password, or the session (refresh token) has ended |
| 403 | `FORBIDDEN` | Signed in, but not allowed (role), the account is disabled, or the `X-Requested-With` header is missing on refresh / logout |
| 404 | `NOT_FOUND` | No such resource |
| 409 | `CONFLICT` | Clashes with existing data or a safety rule, for example an email that is already registered, or removing the last active admin |
| 429 | `RATE_LIMITED` | Too many requests; wait the number of seconds in the `Retry-After` header |
| 500 | `INTERNAL_ERROR` | A bug on our side; the details are only in the server log |

## Lists and paging

List endpoints take three query parameters and return one page:

| Parameter | Default | Rules |
|---|---|---|
| `page` | `0` | the page number, starting at 0; negative, or so large that `page × size` exceeds 2 147 483 647 → `400` |
| `size` | `20` | 1 to 100; larger values are capped at 100, smaller → `400` |
| `sort` | per endpoint | `field` or `field,asc` / `field,desc` (direction in any case, ascending if left out). Only the fields listed for the endpoint are accepted; any other → `400 VALIDATION_FAILED` with an error on `sort` |

```json
{
  "content": [ ... ],
  "page": 0,
  "size": 20,
  "totalElements": 42,
  "totalPages": 3
}
```

`size` is the size actually used (after capping). A page past the end returns an empty `content`. Rows with the same sort value are ordered by id, so paging through a list never skips or repeats a row while the data stays the same.

## Authentication

The API is stateless. Every protected request carries a short-lived **access token** (a JWT) in the `Authorization` header:

```
Authorization: Bearer <accessToken>
```

- You get a token from **sign-up** or **login**. It is valid for **15 minutes** (`expiresIn` = 900 seconds, set by `JWT_ACCESS_TTL`).
- Sign-up and login also start a **session**: they set a **refresh token** in an HttpOnly cookie. When the access token expires, `POST /api/v1/auth/refresh` swaps the cookie for a new access token, without the password. A session lasts as long as the user keeps coming back within **7 days** (`JWT_REFRESH_TTL`): every refresh issues a new refresh token with a fresh 7-day lifetime.
- Public without a token: `POST /api/v1/auth/register`, `/login`, `/refresh`, `/logout`, `GET /actuator/health`, `GET /actuator/info`, the OpenAPI JSON and Swagger UI. **Everything else needs a token**, including unknown paths, which answer `401` instead of `404` to anonymous callers.
- The four public auth endpoints ignore any `Authorization` header, so a client that still sends an expired token can always get a new one or log out.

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

Response `201 Created`, with the refresh-token cookie (see [The refresh-token cookie](#the-refresh-token-cookie)):

```
Set-Cookie: helpdesk_refresh=<token>; Path=/api/v1/auth; Max-Age=604800; Expires=...; Secure; HttpOnly; SameSite=Strict
```

```json
{
  "accessToken": "eyJ0eXAiOiJKV1QiLCJhbGciOiJIUzI1NiJ9...",
  "tokenType": "Bearer",
  "expiresIn": 900,
  "user": {
    "id": 42,
    "email": "asha@example.com",
    "fullName": "Asha Rao",
    "role": "CUSTOMER",
    "active": true,
    "createdAt": "2026-12-02T09:30:00Z",
    "lastLoginAt": null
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

Response `200 OK`: the same body and refresh-token cookie as sign-up. Each login starts a new, separate session, so being signed in on a phone and a laptop are two sessions.

| Situation | Answer |
|---|---|
| Unknown email **or** wrong password | `401 UNAUTHORIZED` "Invalid email or password". Both cases get the same message and take about the same time, so the answer never reveals which emails have an account. |
| Right password, but the account is disabled | `403 FORBIDDEN` "This account is disabled" |
| More than 5 attempts in one minute for the same client address and email | `429 RATE_LIMITED` with a `Retry-After` header (seconds). Every attempt counts, successful or not. |
| Missing fields | `400 VALIDATION_FAILED` |

### POST /api/v1/auth/refresh

Gets a new access token with the refresh-token cookie. No body and no `Authorization` header. The browser sends the cookie by itself; the client must add one header:

```
X-Requested-With: helpdesk
```

Response `200 OK`: the same body as login, plus a **new** cookie. Each refresh token works **once**: the server marks it as used ("rotated") and the new cookie replaces it.

| Situation | Answer |
|---|---|
| Header missing or not exactly `helpdesk` | `403 FORBIDDEN` "This request must include the header X-Requested-With: helpdesk". The cookie is not touched. |
| No cookie, unknown or expired token, logged out, account disabled or deleted | `401 UNAUTHORIZED` "Session expired, please sign in again" |
| A token that was already used, sent again **within 10 seconds** | the same `401`; the session stays valid. This is the normal race of two tabs refreshing at the same moment: one of them got the new cookie. |
| A token that was already used, sent again **later** | the same `401`, and the **whole session is ended**: someone kept a copy of an old token, so the server can't tell the real user from a thief. The user signs in again with their password. |

Every refresh failure has the same message on purpose: it never tells a caller why a token was refused.

### POST /api/v1/auth/logout

Ends the session of the refresh-token cookie and clears the cookie. Requires the same `X-Requested-With: helpdesk` header (otherwise `403`). Needs no access token, and an expired one in the `Authorization` header is ignored.

Response `204 No Content`, with a cookie that makes the browser delete it:

```
Set-Cookie: helpdesk_refresh=; Path=/api/v1/auth; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Secure; HttpOnly; SameSite=Strict
```

Logout always succeeds, even without a cookie or with a token that is unknown or already revoked: the caller is signed out either way. A token that was already used more than 10 seconds ago counts as reuse here too: the session ends just the same, but the server records it as a stolen token, not as a logout. It ends every refresh token of that login, so the same session can't be refreshed from another tab either. The access token the client already holds stays valid until it expires (at most 15 minutes), so the client must also forget it.

### The refresh-token cookie

| Attribute | Value | Why |
|---|---|---|
| name | `helpdesk_refresh` | |
| value | 43 random characters (256 bits, base64url) | the server stores only its SHA-256 hash |
| `HttpOnly` | yes | page scripts can't read it, so an XSS bug can't steal it |
| `SameSite` | `Strict` | the browser never sends it with a request started by another site |
| `Path` | `/api/v1/auth` | it travels only to the auth endpoints, not with every API call |
| `Max-Age` | the token's remaining lifetime (7 days when issued) | the browser drops it when the server would refuse it anyway |
| `Secure` | yes, except in the `dev` profile | HTTPS only; local development runs on plain `http://localhost` |

**Why the extra header?** Refresh and logout are authenticated by the cookie alone, and browsers attach cookies by themselves. `SameSite=Strict` already stops other sites from sending it; the header is a second lock. A cross-site HTML form can't set custom headers, and a cross-site script could only send one after a CORS check that this API never allows.

### How the frontend uses this

1. After login or sign-up, keep the `accessToken` **in memory only** (not in `localStorage`). The browser stores the cookie; the app never sees it.
2. Send `Authorization: Bearer <accessToken>` with every API call.
3. When a call returns `401`, or shortly before `expiresIn` runs out, call `POST /api/v1/auth/refresh` with `X-Requested-With: helpdesk` (and `credentials: "include"` / `withCredentials` if the app is on another origin than the API), store the new access token and retry the call once.
4. If the refresh itself returns `401`, retry it **once** after a short pause: another tab may have refreshed at the same moment, and the browser then already holds the new cookie. If the retry also returns `401`, the session is over: go to the login page.
5. On page reload the in-memory token is gone: call refresh first to restore the session without asking for the password.
6. To log out, call `POST /api/v1/auth/logout` with the header and drop the access token from memory.
7. Let only one refresh run at a time per tab and share its result; parallel refreshes from several tabs are tolerated (see the 10-second rule above).

### GET /api/v1/auth/me

Returns the signed-in user, loaded fresh from the database.

Response `200 OK`:

```json
{
  "id": 42,
  "email": "asha@example.com",
  "fullName": "Asha Rao",
  "role": "CUSTOMER",
  "active": true,
  "createdAt": "2026-12-02T09:30:00Z",
  "lastLoginAt": "2026-12-02T10:05:12Z"
}
```

Errors: `401 UNAUTHORIZED` when the token is missing, malformed, expired, signed with another key or algorithm, or when the account no longer exists or was disabled.

### POST /api/v1/auth/change-password

Any signed-in user changes their own password. Needs an access token. Send the refresh-token cookie too (browsers do this by themselves): the session it belongs to stays signed in.

Request:

```json
{
  "currentPassword": "Secret-pass-2026",
  "newPassword": "Fresh-pass-2027"
}
```

Response `204 No Content`. The new password works at once and the old one stops working. **Every other session of the user ends** (other browsers and devices must sign in again); the session of the cookie sent with this request stays signed in. Without a cookie every session ends, including the current one, so the client should send the user to the login page. Access tokens already issued keep working until they expire (at most 15 minutes).

| Situation | Answer |
|---|---|
| New password breaks the password rules, or equals the current one | `400 VALIDATION_FAILED` with an error on `newPassword` |
| Missing field | `400 VALIDATION_FAILED` |
| Wrong current password | `401 UNAUTHORIZED` "Current password is incorrect" |
| No or invalid access token, or the account was disabled | `401 UNAUTHORIZED` |
| More than 5 attempts in one minute (shared with login, per client address and email) | `429 RATE_LIMITED` with `Retry-After` |

The `401` for a wrong current password is not an expired session: the client should show the message and must not refresh the token and retry.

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

The server only accepts tokens signed with `HS256` and its own key, from issuer `helpdesk`, with a subject and an expiry. Clients should treat the token as opaque: send it, don't parse it. The role inside it is the role at the time it was issued. When an admin changes a user's role, all of that user's sessions end, so their next token (after signing in again) carries the new role; a token issued before the change keeps working until it expires (at most 15 minutes).

## Users (admin only)

Admins manage accounts here. Every endpoint needs an access token with the role `ADMIN`; agents and customers get `403 FORBIDDEN` (before the request body is even checked), and a missing token gets `401`. The server also checks that the caller is **still** an active admin: an admin who was demoted or disabled after their token was issued gets `403` "Your admin access has ended. Please sign in again."

A user looks the same as in `/auth/me`:

```json
{
  "id": 42,
  "email": "ravi@example.com",
  "fullName": "Ravi Kumar",
  "role": "AGENT",
  "active": true,
  "createdAt": "2026-12-02T09:30:00Z",
  "lastLoginAt": null
}
```

### GET /api/v1/users

Lists users, newest first. Paged as described in [Lists and paging](#lists-and-paging).

| Parameter | Meaning |
|---|---|
| `role` | only `CUSTOMER`, `AGENT` or `ADMIN` (another value → `400`) |
| `active` | `true` for active users, `false` for disabled ones |
| `q` | text the email or the full name contains, ignoring case (at most 100 characters). `%` and `_` are matched literally. |
| `sort` | `createdAt` (default, `desc`), `email`, `fullName`, `role`, `lastLoginAt` |

Filters are combined: `GET /api/v1/users?role=AGENT&active=true&q=ravi&sort=fullName,asc&size=10`.

### GET /api/v1/users/{id}

One user, or `404 NOT_FOUND` "User not found".

### POST /api/v1/users

Creates an active account with any role. The person signs in with the given password and can change it with `POST /api/v1/auth/change-password`.

```json
{
  "email": "ravi@example.com",
  "fullName": "Ravi Kumar",
  "role": "AGENT",
  "password": "Agent-pass-2026"
}
```

The email, full name and password follow the same rules as [sign-up](#post-apiv1authregister); `role` is required. Response `201 Created` with a `Location: /api/v1/users/{id}` header and the user. Errors: `400 VALIDATION_FAILED`, `409 CONFLICT` "An account with this email already exists".

### PATCH /api/v1/users/{id}

Changes the full name, role and/or active flag. Only the fields in the body change; a missing or `null` field stays as it is. Email and password can't be changed here.

```json
{ "role": "ADMIN" }
```

```json
{ "active": false }
```

Response `200 OK` with the updated user.

What happens:

| Change | Effect |
|---|---|
| `active: false` | The account is disabled: **every session of the user ends at once**, and login answers `403` "This account is disabled". |
| `role` changes | **Every session of the user ends**, so they sign in again and their new token carries the new role. |
| `active: true` on a disabled user | The account works again; the user signs in with their password. |
| `fullName` only | Just the name changes; sessions are not touched. |

An access token the user already holds keeps working until it expires (at most 15 minutes); only the refresh is refused.

Safety rules:

| Situation | Answer |
|---|---|
| Changing your **own** role or deactivating **yourself** | `409 CONFLICT` "You can't change your own role or deactivate your own account. Ask another admin to do it." Changing your own name is fine. |
| Demoting or deactivating the **last active admin** | `409 CONFLICT` "This is the last active admin. Make another user an active admin first." This holds even when two admins demote each other at the same moment: one of the two requests is refused. |
| Unknown id | `404 NOT_FOUND` |
| Blank or too long `fullName`, unknown `role` | `400 VALIDATION_FAILED` |

Example: create an agent, disable them, and turn them into an admin later.

```bash
TOKEN="<an admin's access token>"
curl -s -X POST http://localhost:8080/api/v1/users \
  -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d '{"email":"ravi@example.com","fullName":"Ravi Kumar","role":"AGENT","password":"Agent-pass-2026"}'
curl -s "http://localhost:8080/api/v1/users?role=AGENT&q=ravi" -H "Authorization: Bearer $TOKEN"
curl -s -X PATCH http://localhost:8080/api/v1/users/42 \
  -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" -d '{"active":false}'
curl -s -X PATCH http://localhost:8080/api/v1/users/42 \
  -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" -d '{"role":"ADMIN","active":true}'
```
