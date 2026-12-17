# API reference

The backend serves a JSON REST API under `/api/v1`. This file explains how to use it; the full, always-current list of operations and schemas is the OpenAPI document:

- Swagger UI: http://localhost:8080/swagger-ui.html
- OpenAPI JSON: http://localhost:8080/v3/api-docs

Times are ISO-8601 in UTC.

## Getting started with the API

One ticket from start to end: a customer signs in, creates a ticket and comments on it, and an agent resolves it. It uses two accounts of the demo data, so start the backend with the profiles `dev,demo` on an empty database first (see [Demo data](DEVELOPMENT.md#demo-data)). With your own accounts, change the emails and passwords.

Run the commands one after the other in the same window.

### With curl (bash)

```bash
API=http://localhost:8080/api/v1
login() {
  curl -s $API/auth/login -H 'Content-Type: application/json' \
    -d "{\"email\": \"$1\", \"password\": \"$2\"}" | sed -E 's/.*"accessToken":"([^"]+)".*/\1/'
}

# 1. Log in as a customer and as an agent
CUSTOMER=$(login aarav.mehta@northbridge.example customer-2026)
AGENT=$(login kavita.iyer@northbridge.example agent-2026)

# 2. The customer creates a ticket. Keep its id
ID=$(curl -s $API/tickets -H "Authorization: Bearer $CUSTOMER" -H 'Content-Type: application/json' \
  -d '{"title": "Fee receipt not received", "description": "I paid on Monday, but no receipt has come.", "categoryId": 2}' \
  | sed -E 's/^\{"id":([0-9]+).*/\1/')
echo "Ticket $ID"

# 3. The customer adds a comment
curl -s $API/tickets/$ID/comments -H "Authorization: Bearer $CUSTOMER" -H 'Content-Type: application/json' \
  -d '{"body": "The UPI reference is 4417 2093 5561."}'

# 4. The agent starts to work on it, and resolves it with an answer
curl -s $API/tickets/$ID/status -H "Authorization: Bearer $AGENT" -H 'Content-Type: application/json' \
  -d '{"status": "IN_PROGRESS"}'
curl -s $API/tickets/$ID/status -H "Authorization: Bearer $AGENT" -H 'Content-Type: application/json' \
  -d '{"status": "RESOLVED", "note": "The receipt is in your inbox now."}'

# 5. What happened, step by step
curl -s $API/tickets/$ID/events -H "Authorization: Bearer $AGENT"
```

### With PowerShell

```powershell
$api = "http://localhost:8080/api/v1"
function Get-Token($email, $password) {
  $body = @{ email = $email; password = $password } | ConvertTo-Json
  (Invoke-RestMethod "$api/auth/login" -Method Post -ContentType "application/json" -Body $body).accessToken
}
function Send-Json($path, $token, $data) {
  Invoke-RestMethod "$api/$path" -Method Post -ContentType "application/json" `
    -Headers @{ Authorization = "Bearer $token" } -Body ($data | ConvertTo-Json)
}

# 1. Log in as a customer and as an agent
$customer = Get-Token "aarav.mehta@northbridge.example" "customer-2026"
$agent = Get-Token "kavita.iyer@northbridge.example" "agent-2026"

# 2. The customer creates a ticket
$ticket = Send-Json "tickets" $customer @{ title = "Fee receipt not received"; description = "I paid on Monday, but no receipt has come."; categoryId = 2 }
$ticket.number

# 3. The customer adds a comment
Send-Json "tickets/$($ticket.id)/comments" $customer @{ body = "The UPI reference is 4417 2093 5561." }

# 4. The agent starts to work on it, and resolves it with an answer
Send-Json "tickets/$($ticket.id)/status" $agent @{ status = "IN_PROGRESS" }
Send-Json "tickets/$($ticket.id)/status" $agent @{ status = "RESOLVED"; note = "The receipt is in your inbox now." }

# 5. What happened, step by step
(Invoke-RestMethod "$api/tickets/$($ticket.id)/events" -Headers @{ Authorization = "Bearer $agent" }).content |
  Format-Table createdAt, type, oldValue, newValue
```

The same works in Swagger UI: run `POST /auth/login` (the accounts are filled in), copy the `accessToken`, click **Authorize** and paste it.

## Errors

Every error is an [RFC 9457](https://www.rfc-editor.org/rfc/rfc9457) problem detail (`Content-Type: application/problem+json`) with an extra `code` that clients can rely on, and a `correlationId` that identifies the request that produced it:

```json
{
  "status": 401,
  "title": "Unauthorized",
  "detail": "Invalid email or password",
  "code": "UNAUTHORIZED",
  "correlationId": "5f2b7c18-9d41-4c0e-9d2a-7c1a6e2b4f83"
}
```

Every error the API itself produces carries `correlationId`. The other examples in this document leave it out, because it is a different value every time and would only be noise. The `X-Correlation-Id` header is the one that is genuinely on every response.

### Correlation ids

Every response, not only an error, carries an `X-Correlation-Id` header, and every log line the request produced carries the same value. Quote it when reporting a problem and the lines behind it can be found without guessing from timestamps.

Send your own in the `X-Correlation-Id` request header to tie several calls together, and it is used as sent. It has to be at most 64 characters of letters, digits, dashes and underscores; anything else is replaced by a generated one, because the value ends up in log files and in a response header.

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

A value of the wrong kind is reported on its field too, whether it is in the JSON body or in the URL. The message says what the field accepts and never repeats the value that was sent:

| Sent | `field` | `message` |
|---|---|---|
| `{"role": "BOSS"}` | `role` | `Must be one of: CUSTOMER, AGENT, ADMIN.` |
| `{"active": "yes"}` | `active` | `Must be true or false.` |
| `{"firstResponseMinutes": "soon"}` | `firstResponseMinutes` | `Must be a whole number.` |
| `{"firstResponseMinutes": "30"}`, `""` | `firstResponseMinutes` | `Must be a whole number.` (text is never read as a number or a boolean, and empty text is not `null`) |
| `PUT /api/v1/sla-policies/CRITICAL` | `priority` | `Must be one of: LOW, MEDIUM, HIGH, URGENT.` |
| `{"firstResponseMinutes": 90.9}` | `firstResponseMinutes` | `Must be a whole number.` (decimals are refused, never cut) |
| `{"resolutionMinutes": 99999999999}` | `resolutionMinutes` | `Is out of range.` |

Two problems have no field, so they get a general detail without an `errors` list: a body that is missing or is not JSON at all ("Request body is missing or is not valid JSON.") and a badly encoded URL such as `?q=100%` ("The query string is not valid. Special characters must be encoded, for example % as %25.").

| HTTP | `code` | Meaning |
|---|---|---|
| 400 | `VALIDATION_FAILED` | A field is missing or invalid, or the body is not valid JSON |
| 401 | `UNAUTHORIZED` | No valid access token, wrong email / password, or the session (refresh token) has ended |
| 403 | `FORBIDDEN` | Signed in, but not allowed (role), the account is disabled, or the `X-Requested-With` header is missing on refresh / logout |
| 404 | `NOT_FOUND` | No such resource |
| 409 | `CONFLICT` | Clashes with existing data or a safety rule, for example an email that is already registered, removing the last active admin, or a ticket that someone else has changed meanwhile |
| 409 | `INVALID_STATUS_TRANSITION` | The [workflow](#status-workflow) doesn't allow this status change; the detail says what is allowed |
| 413 | `UPLOAD_TOO_LARGE` | The uploaded file is larger than the 10 MB this application accepts. Only on endpoints that take a file |
| 429 | `RATE_LIMITED` | Too many requests; wait the number of seconds in the `Retry-After` header |
| 503 | `AI_UNAVAILABLE` | An AI-backed part of the request could not be served: the AI service did not answer, refused, or sent something unreadable. The rest of the helpdesk is unaffected; try again shortly. Only on endpoints that use the AI service |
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
| The account is a **shared demo account** | `403 FORBIDDEN` "This is a shared demo account, so its password is fixed and stays the same for everyone who tries the demo. Sign up for an account of your own to change a password." Only the accounts the `demo` profile seeds; an account somebody registered themselves is never one of them |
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

## Categories

What a ticket is about. Every signed-in user can read them; only admins change them. Agents and customers get `403 FORBIDDEN` on every change (before the body is checked), and an admin whose access has ended since their token was issued gets `403` "Your admin access has ended. Please sign in again."

```json
{
  "id": 2,
  "name": "Billing / Fees",
  "description": "Tuition and other fees, payments, receipts, refunds, scholarships and fee deadlines.",
  "active": true,
  "createdAt": "2026-12-02T09:30:00Z",
  "updatedAt": "2026-12-02T09:30:00Z"
}
```

Six categories exist from the start: General, Billing / Fees, Technical, Academics, Facilities and Account. The description says what belongs in a category; the automatic classifier will read it too, so it is worth writing well.

Names are 1 to 60 characters and unique **ignoring case** ("billing / fees" clashes with "Billing / Fees"). Descriptions are 0 to 500 characters. Surrounding spaces are removed from both.

### GET /api/v1/categories

All active categories, sorted by name ignoring case. Not paged: the list is short.

| Parameter | Meaning |
|---|---|
| `all` | `true` also returns inactive categories. **Admins only**: anyone else gets `403 FORBIDDEN`. |

### GET /api/v1/categories/{id}

One category, also when it is inactive (tickets keep showing their category). `404 NOT_FOUND` "Category not found" otherwise.

### POST /api/v1/categories (admin)

```json
{ "name": "Hostel", "description": "Rooms, mess food, hostel fees and wardens." }
```

`description` is optional. Response `201 Created` with `Location: /api/v1/categories/{id}` and the category. Errors: `400 VALIDATION_FAILED`, `409 CONFLICT` "A category with this name already exists".

### PATCH /api/v1/categories/{id} (admin)

Changes the name, description and/or active flag; a missing or `null` field stays as it is. An empty `description` clears it.

```json
{ "name": "Hostel and mess", "active": false }
```

An inactive category disappears from the normal list, so it can't be picked for new tickets. A category may change the case of its own name. Response `200 OK` with the category. Errors: `400`, `404`, `409` (another category has the name).

### DELETE /api/v1/categories/{id} (admin)

Deletes the category: `204 No Content`, or `404 NOT_FOUND`. A category that any ticket refers to, open or closed, is **deactivated** instead, so those tickets keep it. The answer is `204` as well; read the category afterwards to see which happened.

## SLA policies

How quickly tickets of each priority must get a first public answer and be resolved, in minutes of wall-clock time (nights and weekends count). There is exactly one policy per priority; they can be changed but not created or deleted.

| Priority | First response | Resolution |
|---|---|---|
| `URGENT` | 30 min | 240 min (4 h) |
| `HIGH` | 120 min (2 h) | 1440 min (1 day) |
| `MEDIUM` | 480 min (8 h) | 4320 min (3 days) |
| `LOW` | 1440 min (1 day) | 7200 min (5 days) |

### GET /api/v1/sla-policies

Any signed-in user. All four, from `LOW` to `URGENT`:

```json
[
  { "priority": "LOW", "firstResponseMinutes": 1440, "resolutionMinutes": 7200, "updatedAt": "2026-12-02T09:30:00Z" },
  { "priority": "MEDIUM", "firstResponseMinutes": 480, "resolutionMinutes": 4320, "updatedAt": "2026-12-02T09:30:00Z" },
  { "priority": "HIGH", "firstResponseMinutes": 120, "resolutionMinutes": 1440, "updatedAt": "2026-12-02T09:30:00Z" },
  { "priority": "URGENT", "firstResponseMinutes": 30, "resolutionMinutes": 240, "updatedAt": "2026-12-02T09:30:00Z" }
]
```

### PUT /api/v1/sla-policies/{priority} (admin)

```json
{ "firstResponseMinutes": 60, "resolutionMinutes": 720 }
```

Both values are required whole numbers from 1 to 86400 (60 days), and the first response must be due **before** the resolution. Response `200 OK` with the policy. New deadlines use the new values; tickets that already have due times keep them.

| Problem | Answer |
|---|---|
| Unknown priority in the URL (they are upper case) | `400`, field `priority` |
| Missing, zero, negative or too large value | `400`, field `firstResponseMinutes` or `resolutionMinutes` |
| `firstResponseMinutes` ≥ `resolutionMinutes` | `400`, field `firstResponseMinutes` "First response minutes must be less than resolution minutes." |
| Not an admin | `403` |

## Settings (admin only)

A few settings change how the helpdesk behaves without a deploy. Only these keys exist:

| Key | Type | Default | Allowed | Meaning |
|---|---|---|---|---|
| `ai.auto_apply_classification` | `BOOLEAN` | `false` | `true` / `false` | Apply the AI's suggested category and priority to new tickets at once, without an agent accepting them |
| `ticket.auto_close_days` | `INTEGER` | `3` | 1 to 30 | Days after which a resolved ticket [closes by itself](#deadlines-and-automatic-changes) if the customer does not react |
| `ticket.reopen_window_days` | `INTEGER` | `7` | 1 to 30 | Days after resolution during which the customer can still reopen a ticket. Once it has closed by itself it can't be reopened, so a value above `ticket.auto_close_days` only helps when the customer commented in time |

Every endpoint needs an admin (`403` for anyone else, also for reading). A setting looks like this:

```json
{
  "key": "ticket.auto_close_days",
  "type": "INTEGER",
  "value": 5,
  "defaultValue": 3,
  "overridden": true,
  "min": 1,
  "max": 30,
  "description": "Days after which a resolved ticket closes by itself if the customer does not react.",
  "updatedAt": "2026-12-02T10:15:00Z",
  "updatedBy": 1
}
```

`value` is the value in effect: a JSON boolean or number, depending on the type. `overridden` is `false` (and `updatedAt` / `updatedBy` are `null`) until an admin sets a value; setting the default value explicitly still counts as overridden.

### GET /api/v1/settings

All settings in the order of the table above.

### GET /api/v1/settings/{key}

One setting, for example `GET /api/v1/settings/ticket.auto_close_days`. An unknown key → `404 NOT_FOUND` "Unknown setting".

### PUT /api/v1/settings/{key}

```json
{ "value": 5 }
```

`value` may be a JSON boolean, number or text (`true`, `5` and `"5"` all work); the setting's type decides what is valid. Booleans may be written in any case, and surrounding spaces are ignored. Response `200 OK` with the setting.

| Problem | Answer |
|---|---|
| Unknown key | `404 NOT_FOUND` |
| Missing `value` | `400`, field `value` "Value is required." |
| Not `true` / `false` for a BOOLEAN | `400`, field `value` "Must be true or false." |
| Not a whole number, or out of range, for an INTEGER | `400`, field `value` "Must be a whole number." / "Must be between 1 and 30." |

Example: read the settings, then let resolved tickets close after five days.

```bash
TOKEN="<an admin's access token>"
curl -s http://localhost:8080/api/v1/settings -H "Authorization: Bearer $TOKEN"
curl -s -X PUT http://localhost:8080/api/v1/settings/ticket.auto_close_days \
  -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" -d '{"value":5}'
```

## Tickets

Every signed-in user can use these endpoints. What they see and may set depends on their role:

| | Customer | Agent / admin |
|---|---|---|
| See | only their own tickets | every ticket, also those of disabled customers |
| Create | for themselves, always with priority `MEDIUM` | for an active customer (`customerId` is required), with any priority |
| Change | title and description while `OPEN`; cancel, confirm, reopen and escalate | priority, category, assignee and status |
| [Comment](#comments) | publicly, on their own tickets | publicly or internally, on every ticket |
| [History](#events) | no | of every ticket |

The role is read from the database on each request, not from the access token. A disabled user gets `401 UNAUTHORIZED` at once, and a demoted agent sees only their own tickets, even while their old token is still valid.

```json
{
  "id": 1042,
  "number": "HD-1042",
  "title": "Fee receipt shows the wrong amount",
  "description": "I paid 12,000 on 1 December, but the receipt says 10,000.",
  "status": "OPEN",
  "priority": "MEDIUM",
  "category": { "id": 2, "name": "Billing / Fees" },
  "customer": { "id": 7, "fullName": "Asha Patel", "email": "asha@example.com" },
  "assignee": null,
  "firstResponseDueAt": "2026-12-07T17:30:00Z",
  "resolutionDueAt": "2026-12-10T09:30:00Z",
  "firstRespondedAt": null,
  "resolvedAt": null,
  "closedAt": null,
  "firstResponseBreached": false,
  "resolutionBreached": false,
  "escalatedAt": null,
  "escalationReason": null,
  "commentCount": 0,
  "createdAt": "2026-12-07T09:30:00Z",
  "updatedAt": "2026-12-07T09:30:00Z",
  "version": 0
}
```

- **`number`** is what people use: `HD-` and the ticket's id. Numbers start at HD-1001, are unique and never change. They go up, but a number can be skipped.
- **`status`** is `OPEN`, `IN_PROGRESS`, `WAITING_ON_CUSTOMER`, `RESOLVED` or `CLOSED`. New tickets are `OPEN`. See the [workflow](#status-workflow).
- **`category`** and **`assignee`** are `null` when there is none. A category stays on the ticket after it is deactivated.
- **`firstResponseDueAt`** and **`resolutionDueAt`** are `createdAt` plus the minutes of the [SLA policy](#sla-policies) for the priority, at the moment the ticket is created or gets a new priority. A later change of the policy doesn't move them.
- **`firstRespondedAt`** is when an agent or admin first changed the status or wrote a public [comment](#comments).
- **`firstResponseBreached`** and **`resolutionBreached`** say that a deadline was missed. See [deadlines](#deadlines-and-automatic-changes).
- **`escalatedAt`** and **`escalationReason`** are set when the customer [escalates](#post-apiv1ticketsidescalate) the ticket. A missed deadline raises the priority without setting them.
- **`commentCount`** is the number of comments the caller can read. Internal ones count only for agents and admins, so a customer and an agent can see different numbers.
- **`version`** goes up with every change of the ticket, but not with a comment that only adds to the conversation. Send it back with your own changes, so you never overwrite [someone else's](#when-two-people-change-the-same-ticket).

### POST /api/v1/tickets

A customer:

```json
{ "title": "Fee receipt shows the wrong amount", "description": "I paid 12,000 on 1 December, but the receipt says 10,000.", "categoryId": 2 }
```

An agent or admin, for a customer:

```json
{ "title": "Projector in room 204 is broken", "description": "Reported by phone. Exam there at 14:00.", "customerId": 7, "priority": "URGENT" }
```

| Field | Rules |
|---|---|
| `title` | Required, 5 to 150 characters |
| `description` | Required, 10 to 5000 characters |
| `categoryId` | Optional; an active category |
| `priority` | Agents and admins only. Optional, `MEDIUM` by default |
| `customerId` | Agents and admins only, and required for them; an active user with the role `CUSTOMER` |

Surrounding spaces and line breaks are removed from both texts first. An emoji counts as one character. Null characters and broken emoji are refused.

Response `201 Created` with `Location: /api/v1/tickets/{id}` and the ticket. Every problem is `400 VALIDATION_FAILED` on its field:

| Problem | Field and message |
|---|---|
| A customer sends `priority` | `priority` "Only agents and admins can set the priority." |
| A customer sends `customerId`, even their own id | `customerId` "Only agents and admins can create a ticket for a customer." |
| An agent or admin leaves out `customerId` | `customerId` "Customer is required." |
| Unknown or disabled user, or not a customer | `customerId` "Must be the id of an active customer." |
| Unknown or inactive category | `categoryId` "Must be the id of an active category." |

A field that is `null` counts as left out.

### GET /api/v1/tickets/{id}

One ticket, by its `id` (not its number). For a customer, someone else's ticket gives the same `404 NOT_FOUND` "Ticket not found" as one that doesn't exist.

### Status workflow

```mermaid
stateDiagram-v2
    [*] --> OPEN
    OPEN --> IN_PROGRESS: agent starts
    OPEN --> CLOSED: customer cancels
    IN_PROGRESS --> WAITING_ON_CUSTOMER: agent needs an answer
    WAITING_ON_CUSTOMER --> IN_PROGRESS: work goes on
    IN_PROGRESS --> RESOLVED: agent solved it
    WAITING_ON_CUSTOMER --> RESOLVED: agent solved it
    RESOLVED --> IN_PROGRESS: reopened
    RESOLVED --> CLOSED: customer confirms
    CLOSED --> [*]
```

These are all the moves there are. "Customer" is the customer the ticket belongs to.

| From | To | Customer | Agent | Admin | What else changes |
|---|---|---|---|---|---|
| `OPEN` | `IN_PROGRESS` | no | yes | yes | Nobody assigned yet: the caller becomes the assignee |
| `OPEN` | `CLOSED` | yes (cancel) | no | yes | `closedAt` is set |
| `IN_PROGRESS` | `WAITING_ON_CUSTOMER` | no | yes | yes | |
| `IN_PROGRESS` | `RESOLVED` | no | yes | yes | `resolvedAt` is set |
| `WAITING_ON_CUSTOMER` | `IN_PROGRESS` | by [commenting](#comments) | yes | yes | |
| `WAITING_ON_CUSTOMER` | `RESOLVED` | no | yes | yes | `resolvedAt` is set |
| `RESOLVED` | `IN_PROGRESS` | yes, for some days | yes | yes | Reopened: `resolvedAt` is cleared |
| `RESOLVED` | `CLOSED` | yes (confirm) | no | yes | `closedAt` is set |

- A closed ticket stays closed.
- The application closes a `RESOLVED` ticket itself [after some days](#deadlines-and-automatic-changes).
- The customer can reopen until `resolvedAt` plus `ticket.reopen_window_days` days ([settings](#settings-admin-only), 7 by default). Agents and admins can always reopen.
- Any agent can move any ticket, also one that a colleague is assigned to.
- The first status change by an agent or admin sets `firstRespondedAt`, if it is still empty. It makes no difference whether it has a note, or whether the note is internal.

### POST /api/v1/tickets/{id}/status

```json
{ "status": "RESOLVED", "note": "The new receipt is in your inbox." }
```

| Field | Rules |
|---|---|
| `status` | Required |
| `note` | Optional, 1 to 5000 characters. Saved as a [comment](#comments) by the caller, together with the new status: either both are saved or neither |
| `internal` | Optional, `false` by default. `true` hides the note from the customer; agents and admins only, and only together with a `note` |

Customers can add a note too, for example why they cancel or reopen. A note is the only way to leave a last word on a ticket while closing it.

Response `200 OK` with the ticket.

| Problem | Answer |
|---|---|
| `status` is missing or unknown | `400 VALIDATION_FAILED` on `status` |
| `note` is blank, too long or has invalid characters | `400 VALIDATION_FAILED` on `note` |
| A customer sends `internal: true` | `400 VALIDATION_FAILED` on `internal` "Only agents and admins can write internal comments." |
| `internal: true` without a `note` | `400 VALIDATION_FAILED` on `internal` "Only allowed together with a note." |
| The workflow has no such move, or not for the caller (the current status again, too) | `409 INVALID_STATUS_TRANSITION`, for example "You can't move a ticket from OPEN to CLOSED. From OPEN you can move it to: IN_PROGRESS." |
| The customer reopens too late | `409 INVALID_STATUS_TRANSITION` "A ticket can only be reopened within 7 days after it was resolved. Please create a new ticket instead." |
| Someone else changed the ticket at the same moment | `409 CONFLICT`, see [below](#when-two-people-change-the-same-ticket) |

### POST /api/v1/tickets/{id}/assign

```json
{ "assigneeId": 3, "version": 0 }
```

`assigneeId: null` unassigns the ticket. The field must be sent: an empty body `{}` is an error and does not unassign. `version` is optional here. Response `200 OK` with the ticket. The status does not change.

| Who | May |
|---|---|
| Agent | take a free ticket (their own id) and give back their own (`null`) |
| Admin | assign any active agent or admin, also when someone else has the ticket, and unassign anyone |

Asking for the current assignee changes nothing and is a `200`, also with an old `version`, so a request can safely be repeated.

| Problem | Answer |
|---|---|
| A customer calls this | `403 FORBIDDEN` (`404` for someone else's ticket) |
| An agent assigns or unassigns somebody else | `403 FORBIDDEN` "Agents can only assign tickets to themselves or give back their own." |
| `assigneeId` is missing or a text, even an empty one | `400 VALIDATION_FAILED` on `assigneeId` |
| Unknown or disabled user, or a customer | `400 VALIDATION_FAILED` on `assigneeId` "Must be the id of an active agent or admin." |
| An agent takes a ticket that a colleague has | `409 CONFLICT` "This ticket is already assigned to someone else. An admin can reassign it." |
| The ticket is `CLOSED` | `409 CONFLICT` "A closed ticket can't be changed." |
| The `version` is old | `409 CONFLICT`, see [below](#when-two-people-change-the-same-ticket) |

### PATCH /api/v1/tickets/{id}

```json
{ "priority": "HIGH", "categoryId": 2, "version": 3 }
```

| Field | Who | When | Rules |
|---|---|---|---|
| `title`, `description` | the customer | while `OPEN` | as for a new ticket |
| `priority` | agent, admin | until `CLOSED` | sets new due times |
| `categoryId` | agent, admin | until `CLOSED` | an active category; the current one may stay |
| `version` | everyone | | **Required**: the `version` of the ticket you last read |

A field that is missing or `null` stays as it is, so a category can be changed but not removed. Response `200 OK` with the ticket and its new `version`.

**A new priority** counts both due times again: `createdAt` plus the minutes of the SLA policy as it is now. A breach mark (`firstResponseBreached`, `resolutionBreached`) is removed if its own new due time is still in the future; otherwise it stays. This request never sets a mark; if a new due time is already in the past, the next check does. A `RESOLVED` ticket gets the new priority but keeps its due times and marks, because they say how it went. Sending the current priority changes nothing.

| Problem | Answer |
|---|---|
| `version` is missing | `400 VALIDATION_FAILED` on `version` |
| A customer sends `priority` or `categoryId`, or an agent or admin sends `title` or `description` | `400 VALIDATION_FAILED` on each of these fields |
| Unknown or inactive category | `400 VALIDATION_FAILED` on `categoryId` |
| The `version` is old | `409 CONFLICT`, see [below](#when-two-people-change-the-same-ticket) |
| The customer edits a ticket that is no longer `OPEN` | `409 CONFLICT` "You can only edit a ticket while it is OPEN." |
| The ticket is `CLOSED` | `409 CONFLICT` "A closed ticket can't be changed." |

### POST /api/v1/tickets/{id}/escalate

For the customer, when a ticket can't wait:

```json
{ "reason": "The exam is tomorrow and I still can't log in." }
```

The priority goes up one level, the due times and breach marks follow as for a new priority, and `escalatedAt` and `escalationReason` are set. An `URGENT` ticket keeps its priority and due times; the team still sees the reason. Response `200 OK` with the ticket.

| Problem | Answer |
|---|---|
| `reason` is missing, or not 10 to 500 characters | `400 VALIDATION_FAILED` on `reason` |
| An agent or admin calls this | `403 FORBIDDEN` "Only the customer can escalate a ticket." They change the priority instead |
| The ticket was escalated before | `409 CONFLICT` "This ticket has already been escalated." |
| The ticket is `RESOLVED` or `CLOSED` | `409 CONFLICT` "A resolved or closed ticket can't be escalated." |

### Deadlines and automatic changes

**Missed deadlines.** Once a minute the application looks for `OPEN`, `IN_PROGRESS` and `WAITING_ON_CUSTOMER` tickets whose deadline has passed. A deadline is missed from the exact moment it is due.

| Deadline | Missed when | Mark |
|---|---|---|
| First response | `firstResponseDueAt` has come and `firstRespondedAt` is empty | `firstResponseBreached` |
| Resolution | `resolutionDueAt` has come and the ticket is not resolved | `resolutionBreached` |

Each missed deadline also raises the priority by one level, until `URGENT`. The due times are counted again as for a new priority, but never get later. The customer can still escalate once themselves.

- An answer, a solution or a cancellation that comes too late, but before the next check, sets the mark in that same request. The priority then stays.
- `RESOLVED` and `CLOSED` tickets get no new marks.
- A reopened ticket keeps its due times. If the resolution was due in the meantime, the next check marks it.

**Closing.** Once an hour the application closes tickets that have been `RESOLVED` for `ticket.auto_close_days` days ([settings](#settings-admin-only), 3 by default). It adds a public comment that says why. When the customer commented after `resolvedAt`, the ticket stays `RESOLVED` until the team answers with a public comment: the customer may have written "still broken". The same number of days then counts from that answer.

All of this is in the [history](#events) with `actor: null`.

### When two people change the same ticket

Every change in this chapter raises the ticket's `version`. A change is refused with `409 CONFLICT` "Someone else changed this in the meantime. Load it again and retry." and saves nothing

- when the `version` in the request is not the current one (`PATCH` always, `assign` if it is sent), or
- when two requests arrive at the same moment: the first one wins, whatever the two wanted to change.

Read the ticket again, show the new state, and let the user decide.

The [automatic changes](#deadlines-and-automatic-changes) count as well: they raise the `version`, and a request at the same moment can lose against them.

[Comments](#comments) never get this error. They wait for a moment instead, and each one is saved. Most comments don't raise the `version`, so they don't get in the way of somebody who is editing the ticket. Two kinds do, because they change the ticket itself: the customer's answer that moves it back to `IN_PROGRESS`, and the first response.

All changes answer `404 NOT_FOUND` for an unknown ticket and, to a customer, for someone else's.

### GET /api/v1/tickets

One [page](#lists-and-paging) of tickets, newest first by default. Customers get their own tickets, agents and admins all of them.

| Parameter | Who | Meaning |
|---|---|---|
| `status` | all | `OPEN`, `IN_PROGRESS`, `WAITING_ON_CUSTOMER`, `RESOLVED`, `CLOSED`; can be repeated |
| `priority` | all | `LOW`, `MEDIUM`, `HIGH`, `URGENT`; can be repeated |
| `categoryId` | all | tickets in this category, also an inactive one |
| `q` | all | text search, see below; at most 100 characters and 10 words |
| `createdFrom` | all | created at or after this moment |
| `createdTo` | all | created **before** this moment |
| `assigneeId` | agent, admin | tickets assigned to this user, also a former agent |
| `unassigned` | agent, admin | `true`: nobody is assigned; `false`: somebody is |
| `customerId` | agent, admin | tickets of this customer, also a disabled one |
| `breached` | agent, admin | `true`: missed the first-response or the resolution deadline (or both); `false`: missed neither. See [deadlines](#deadlines-and-automatic-changes) |
| `sort` | all | `createdAt` (default, `desc`), `updatedAt`, `priority`, `status`, `number`, `firstResponseDueAt`, `resolutionDueAt` |

**Combining.** A ticket must match every parameter that is sent (AND). Several values of `status` or `priority` mean any of them (OR): `status=OPEN&status=IN_PROGRESS` or `status=OPEN,IN_PROGRESS`. The other parameters take one value. An empty parameter (`status=`) counts as left out.

**Times** are ISO-8601 with a time zone: `2026-12-01T00:00:00Z` or `2026-12-01T00:00:00+05:30` (write the `+` as `%2B` in a URL). A plain date like `2026-12-01` is refused, because a day starts at a different moment in every time zone. All of December in UTC is `createdFrom=2026-12-01T00:00:00Z&createdTo=2027-01-01T00:00:00Z`.

**Text search.** `q` is split at spaces, and every word must be found:

- in the title or the description, ignoring upper and lower case, also inside a longer word: `ceip` finds "Receipt". The words can be in any order, one in the title and another in the description.
- or, if the word is a number with or without `HD-`, at the start of the ticket number: `HD-1042`, `hd-1042` and `1042` find HD-1042; `104` finds it too, with every other number that starts with 104. Tickets that mention the number in their text are found as well.

Punctuation is searched as it is typed, and `%`, `_` and `\` have no special meaning. `wi-fi` finds "Wi-Fi", but `wifi` doesn't. Word forms and typing mistakes are not recognized: `print` finds "printer", but `printing` doesn't. Results are sorted like any other list, not by how well they match.

**Sorting.** Priorities sort from `LOW` to `URGENT`, statuses in workflow order (`OPEN` to `CLOSED`) and numbers by value. `sort=priority,desc` puts the urgent tickets first, `sort=resolutionDueAt,asc` the ones that are due next.

Unknown ids are not an error; they just match nothing. These are `400 VALIDATION_FAILED`:

| Problem | Field and message |
|---|---|
| Unknown status or priority | `status` "Must be one of: OPEN, IN_PROGRESS, WAITING_ON_CUSTOMER, RESOLVED, CLOSED." |
| A date without time and time zone, or a year outside 1 to 9999 | `createdFrom` / `createdTo` "Must be a date and time with a time zone, for example 2026-12-01T00:00:00Z." |
| The period ends before it starts | `createdFrom` "Must not be after createdTo." |
| `assigneeId` together with `unassigned=true` | `unassigned` "Can't be combined with assigneeId." |
| `q` is longer than 100 characters, or has more than 10 words | `q` "Search text must be at most 100 characters long." / "Search for at most 10 words." |
| A parameter other than `status` and `priority` is repeated | that field, "Must be sent only once." |
| A null character in `q` | `q` "Search text must not contain invalid characters." |
| A customer sends `assigneeId`, `unassigned`, `customerId` (even their own id) or `breached` | that field, "Only agents and admins can use this filter." |

Examples:

```bash
TOKEN="<an access token>"
LIST="http://localhost:8080/api/v1/tickets"
# Create a ticket (as a customer) and search your own tickets
curl -s -X POST $LIST -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d '{"title":"Wi-Fi is down","description":"No network in the hostel since morning."}'
curl -s "$LIST?q=wi-fi%20hostel" -H "Authorization: Bearer $TOKEN"
# As an agent: open or in progress, urgent, not assigned yet, due next on top
curl -s "$LIST?status=OPEN&status=IN_PROGRESS&priority=URGENT&unassigned=true&sort=resolutionDueAt,asc" -H "Authorization: Bearer $TOKEN"
# As an agent: one colleague's tickets of December, second page
curl -s "$LIST?assigneeId=3&createdFrom=2026-12-01T00:00:00Z&createdTo=2027-01-01T00:00:00Z&page=1" -H "Authorization: Bearer $TOKEN"
```

## Comments

The conversation on a ticket. **Public** comments are messages between the customer and the team. **Internal** ones are notes for the team: customers never get them, not in the list, not by their id, and not in any count.

| | Customer | Agent / admin |
|---|---|---|
| Read | public comments on their own tickets | all comments on every ticket |
| Write | public comments on their own tickets | public and internal comments on every ticket |

Comments can't be edited or deleted.

```json
{
  "id": 311,
  "body": "We are on it. The new receipt comes tomorrow.",
  "internal": false,
  "source": "HUMAN",
  "author": { "id": 3, "fullName": "Ravi Shah", "role": "AGENT" },
  "createdAt": "2026-12-07T10:05:00Z"
}
```

- **`author`** has a name and a role, but no email address: customers see who answered them, and can't write to that person outside the ticket. `role` is the author's role when they wrote the comment, so an answer from the team stays one after a colleague's role changes.
- **`source`** is `HUMAN` for people and `SYSTEM` for comments the application writes itself, for example when it closes a ticket. These have **`author: null`**. `AI_ASSISTED` is reserved for suggested replies, which don't exist yet.

### POST /api/v1/tickets/{id}/comments

```json
{ "body": "The projector lamp is ordered, 2 days.", "internal": true }
```

| Field | Rules |
|---|---|
| `body` | Required, 1 to 5000 characters. Surrounding spaces and line breaks are removed first. Only invisible characters, such as a single non-breaking space, count as blank |
| `internal` | Optional, `false` by default. Only agents and admins can send `true` |

Response `201 Created` with `Location: /api/v1/tickets/{id}/comments/{commentId}` and the comment. What else happens, together with the comment or not at all:

| Comment | `firstRespondedAt` | Status | `updatedAt` |
|---|---|---|---|
| Public, by an agent or admin | set, if it is still empty | stays | now |
| Internal | stays | stays | now |
| By the customer, ticket is `WAITING_ON_CUSTOMER` | stays | becomes `IN_PROGRESS` | now |
| By the customer, any other status | stays | stays | now |

The first response and the move to `IN_PROGRESS` also raise the ticket's `version`. Read the ticket again before you change it.

A comment on a `RESOLVED` ticket doesn't reopen it. A comment by the customer keeps it from [closing by itself](#deadlines-and-automatic-changes) until the team has answered, also a "thank you". To reopen it, the customer [changes the status](#post-apiv1ticketsidstatus), with a note if they like.

| Problem | Answer |
|---|---|
| `body` is missing, blank, too long or has invalid characters | `400 VALIDATION_FAILED` on `body` |
| A customer sends `internal: true` | `400 VALIDATION_FAILED` on `internal` "Only agents and admins can write internal comments." Nothing is saved |
| Unknown ticket or, for a customer, someone else's | `404 NOT_FOUND` "Ticket not found" |
| The ticket is `CLOSED`, for everyone and for internal comments too | `409 CONFLICT` "This ticket is closed, so it can't get any more comments." |

### GET /api/v1/tickets/{id}/comments

One [page](#lists-and-paging) of comments, oldest first. `sort=createdAt,desc` puts the newest first; there are no other sort fields. For a customer, `totalElements` and `totalPages` count only public comments.

### GET /api/v1/tickets/{id}/comments/{commentId}

One comment. `404 NOT_FOUND` "Comment not found" if it doesn't exist, belongs to another ticket, or is internal and the caller is a customer.

Examples:

```bash
TOKEN="<an access token>"
TICKET="http://localhost:8080/api/v1/tickets/1042"
curl -s -X POST $TICKET/comments -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d '{"body":"Any news?"}'
curl -s "$TICKET/comments?size=50" -H "Authorization: Bearer $TOKEN"
# As an agent: ask the customer something and wait for the answer
curl -s -X POST $TICKET/status -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d '{"status":"WAITING_ON_CUSTOMER","note":"Can you send me a photo of the receipt?"}'
```

## Events

The history of a ticket: what happened, when and by whom. The application writes an event together with every change, so there is never one without the other. Nobody can add, edit or delete events.

### GET /api/v1/tickets/{id}/events

Agents and admins only. One [page](#lists-and-paging) of events, oldest first. `sort=createdAt,desc` puts the newest first; there are no other sort fields.

```json
{
  "id": 512,
  "type": "ASSIGNED",
  "actor": { "id": 4, "fullName": "Meera Joshi", "role": "ADMIN" },
  "oldValue": "Ravi Shah (#3)",
  "newValue": "Meera Joshi (#4)",
  "createdAt": "2026-12-08T10:05:00Z"
}
```

- **`actor`** is who did it, with the role they had at that moment. It is `null` when the system did it.
- **`oldValue`** and **`newValue`** depend on the type. People and categories are written as `name (#id)`, with the name they had at that moment.

| Type | When | `oldValue` | `newValue` |
|---|---|---|---|
| `CREATED` | The ticket was created. The actor is the customer, or the agent or admin who did it for them | `null` | `OPEN` |
| `STATUS_CHANGED` | Any status change, also the one back to `IN_PROGRESS` when the customer answers. The actor is then the customer. When a ticket closes by itself, the actor is `null` | status | status |
| `ASSIGNED` | Assigned, reassigned or unassigned, also by starting work on a free ticket | person, or `null` for nobody | person, or `null` for nobody |
| `PRIORITY_CHANGED` | Any change of the priority, also by an escalation or a missed deadline | priority | priority |
| `CATEGORY_CHANGED` | A new category | category, or `null` for none | category |
| `FIELDS_CHANGED` | The customer edited the text | `null` | `title`, `description` or `title, description` |
| `COMMENTED` | A comment or a status note | `null` | `PUBLIC` or `INTERNAL` |
| `ESCALATED` | The customer escalated the ticket; the reason is on the ticket. With actor `null`: a missed deadline raised the priority | `null` | `null` |
| `SLA_BREACHED` | A deadline was missed. The actor is always `null` | `null` | `FIRST_RESPONSE` or `RESOLUTION` |
| `AI_CLASSIFIED` | The AI suggested a category and a priority for the ticket. The actor is always `null`. See [the AI's suggestion](#the-ais-suggestion) | `null` | `null` |
| `AI_SUGGESTION_ACCEPTED` | An agent agreed with that suggestion. The `CATEGORY_CHANGED` and `PRIORITY_CHANGED` it caused are written beside it. Applying a suggestion automatically does **not** write this event | `null` | `null` |
| `MARKED_DUPLICATE` | Reserved for a feature that doesn't exist yet | | |

One request can write several events, one for each fact. An agent who starts a free ticket with a note leaves `STATUS_CHANGED`, `ASSIGNED` and `COMMENTED`. A request that changes nothing, such as assigning the current assignee again, leaves none.

Events never contain the text of a ticket or a comment. Tickets from before this feature have no events for what happened to them earlier.

| Problem | Answer |
|---|---|
| A customer asks for the history of their own ticket | `403 FORBIDDEN` "Only agents and admins can read the history of a ticket." |
| Unknown ticket or, for a customer, someone else's | `404 NOT_FOUND` "Ticket not found" |

```bash
curl -s "http://localhost:8080/api/v1/tickets/1042/events?size=50" -H "Authorization: Bearer $TOKEN"
```

## The AI's suggestion

Shortly after a ticket is created, the AI suggests a category and a priority for it. Nobody has to ask: the backend sends the ticket's title, its description and the active categories to the AI service by itself, and stores what comes back. The ticket is **not** changed by this - the suggestion sits beside the ticket until an agent accepts or rejects it. On a deployment running without an AI service nothing happens at all and every ticket stays at `NONE`.

The whole thing runs in the background, so a suggestion appears a second or two after the ticket, not with it.

### GET /api/v1/tickets/{ticketId}/ai/classification

Agents and admins only.

```json
{
  "ticketId": 1042,
  "status": "SUGGESTED",
  "suggestedCategory": { "id": 2, "name": "Billing / Fees", "active": true },
  "suggestedPriority": "HIGH",
  "confidence": 0.880,
  "classifiedAt": "2026-12-09T09:30:12Z"
}
```

| `status` | What it means |
|---|---|
| `NONE` | Nobody has asked the AI about this ticket. Normal for every ticket where no AI service is running, and for tickets created before this feature |
| `PENDING` | The AI has been asked and has not answered yet |
| `SUGGESTED` | There is a suggestion waiting for an agent to decide about |
| `ACCEPTED` | It was applied to the ticket, by an agent or by the setting below |
| `REJECTED` | An agent turned it down. The suggested values are kept, so you can still see what was turned down |
| `FAILED` | The AI service could not answer. Nothing was suggested and nothing was changed |

- **`suggestedCategory`** is `null` when the AI found none of the categories fitting, which is a real answer and not a failure. `active` is `false` when an admin has switched that category off since; such a suggestion can no longer be accepted.
- **`confidence`** is between 0 and 1, to three decimal places, and is `null` until there is a suggestion.
- A `status` of `NONE` is an answer, not a missing thing: there is no `404` here except for a ticket that does not exist.

### POST /api/v1/tickets/{ticketId}/ai/classification/accept

Agents and admins only, and only while the status is `SUGGESTED`. Puts the suggested category and priority on the ticket, sets the status to `ACCEPTED`, and answers the same body as the GET. Changing the priority moves the ticket's deadlines, exactly as changing it by hand does.

The history gets `AI_SUGGESTION_ACCEPTED` plus a `CATEGORY_CHANGED` and a `PRIORITY_CHANGED` for whatever actually changed, all with you as the actor.

### POST /api/v1/tickets/{ticketId}/ai/classification/reject

Agents and admins only, and only while the status is `SUGGESTED`. Sets the status to `REJECTED` and changes nothing about the ticket. The suggested values stay, so the UI can still show them. Nothing is written to the ticket's history, because nothing happened to the ticket.

| Problem | Answer |
|---|---|
| A customer asks about any of the three, their own ticket included | `403 FORBIDDEN` "Only agents and admins can work with the AI's suggestions." |
| Unknown ticket or, for a customer, someone else's | `404 NOT_FOUND` "Ticket not found" |
| Accepting or rejecting when the status is not `SUGGESTED` | `409 CONFLICT` "There is no AI suggestion waiting for a decision on this ticket." |
| Accepting a suggestion whose category has been switched off since | `409 CONFLICT` "The suggested category is no longer available. Set the category by hand instead." The suggestion is left as it was |
| The ticket is `CLOSED` | `409 CONFLICT` "A closed ticket can't be changed." |

### Applying suggestions automatically

The setting [`ai.auto_apply_classification`](#settings-admin-only) lets the system apply a suggestion with nobody looking at it. It is off by default, and when it is on a suggestion is applied only when **all three** hold:

- the setting is on, **and**
- the customer chose no category themselves - their own choice is never overruled, **and**
- the confidence is at least **0.85**.

The ticket then goes straight to `ACCEPTED` and the `CATEGORY_CHANGED` and `PRIORITY_CHANGED` events are written with no actor, so the history says the system did it. No `AI_SUGGESTION_ACCEPTED` is written: nobody agreed with anything.

```bash
# What does the AI think about this ticket, and apply it if it looks right
curl -s http://localhost:8080/api/v1/tickets/1042/ai/classification -H "Authorization: Bearer $AGENT"
curl -s -X POST http://localhost:8080/api/v1/tickets/1042/ai/classification/accept -H "Authorization: Bearer $AGENT"
```

## The knowledge base (admin only)

The policy documents the AI answers from. An admin uploads a PDF, plain text or Markdown file; the application stores it, splits it into overlapping chunks of about 1200 characters, turns each chunk into an embedding and keeps them ready to be searched. Agents and customers get `403` on every endpoint here.

**Indexing is not part of the upload.** The upload is answered as soon as the file is stored, with the document at `PENDING`. The AI service is called afterwards, on a pool of its own, and the document then says `INDEXED` with a chunk count or `FAILED` with a reason. Poll the document, or the list, to see which. On a deployment running without an AI service - which is how the public demo runs - documents are stored and stay `PENDING`; nothing fails.

```json
{
  "id": 7,
  "title": "Fees and refunds policy",
  "filename": "fees-and-refunds.md",
  "contentType": "text/markdown",
  "sizeBytes": 4312,
  "status": "INDEXED",
  "errorMessage": null,
  "chunkCount": 6,
  "createdAt": "2026-12-15T10:02:41Z",
  "updatedAt": "2026-12-15T10:02:48Z"
}
```

| Field | Meaning |
|---|---|
| `status` | `PENDING` (stored, not indexed yet), `INDEXED` (searchable), `FAILED` (see `errorMessage`) |
| `errorMessage` | Only with `FAILED`: one sentence saying what to do about it, for example that a scanned PDF has no text in it |
| `chunkCount` | How many pieces the document was split into. `0` until it is indexed |

The file itself is **never** returned by any of these endpoints, and neither is who uploaded it.

### POST /api/v1/kb/documents

`multipart/form-data` with two parts:

| Part | What |
|---|---|
| `file` | The document. `application/pdf`, `text/plain` or `text/markdown`, at most 10 MB |
| `title` | What to call it in the list, 1 to 200 characters |

```bash
curl -X POST http://localhost:8080/api/v1/kb/documents \
  -H "Authorization: Bearer $TOKEN" \
  -F "file=@fees-and-refunds.md;type=text/markdown" \
  -F "title=Fees and refunds policy"
```

Answers `201` with the document at `PENDING`, and a `Location` header pointing at it.

A file's declared type is checked against its first bytes, so a spreadsheet renamed to `.pdf` is refused here (`400 VALIDATION_FAILED`, with `file` in the `errors` list) rather than three minutes later by the AI service. Everything wrong with the form is reported at once. A file over 10 MB is refused with `413 UPLOAD_TOO_LARGE`.

### GET /api/v1/kb/documents

Every document, newest first. A plain array, not a page: a knowledge base is tens of documents, not thousands.

### GET /api/v1/kb/documents/{id}

One document, which is how indexing is followed after an upload.

### DELETE /api/v1/kb/documents/{id}

Removes the document **and every chunk of it**, so the AI stops answering from it. `204`, and the chunks go in the same transaction as the document. There is no undo.

### POST /api/v1/kb/documents/{id}/reindex

Puts the document back to `PENDING` and sends it to the AI service again. Allowed whatever state it is in: for a document that failed, and for re-embedding the whole knowledge base after the embedding model changes. Answers `200` at once with the document at `PENDING`; the status says how it went.


## Notifications

What happened to the tickets that concern you. Everybody sees only their own notifications. They are written just after the change, in the background, so a new one can show up a moment later.

```json
{
  "id": 301,
  "type": "TEAM_REPLIED",
  "message": "Ravi Kumar replied to your ticket HD-1042.",
  "ticketId": 1042,
  "readAt": null,
  "createdAt": "2026-12-08T10:15:30.123456Z"
}
```

- **`message`** is ready to show, on one line. It has names and the ticket number, never the title or a text from the conversation.
- **`readAt`** is `null` while it is unread.
- **`createdAt`** is when it happened.

### GET /api/v1/notifications

One [page](#lists-and-paging) of your notifications, newest first. `unread=true` gives only the unread ones. `sort` is not supported.

### GET /api/v1/notifications/unread-count

`{ "unreadCount": 3 }`, for the number on the bell. Cheap enough to ask for every 30 seconds.

### POST /api/v1/notifications/{id}/read

Marks one as read. `204 No Content`, also when it was read before. An unknown id or somebody else's is `404 NOT_FOUND`.

### POST /api/v1/notifications/read-all

Marks all of yours as read. `204 No Content`.

### Who is told what

- Nobody is told about what they did themselves.
- One action gives each person at most one notification: the first row that fits, from top to bottom. An agent who resolves a ticket with a note sends the customer `TICKET_RESOLVED`, not `TEAM_REPLIED` as well.
- Disabled users are told nothing. Notifications for the team only go to people who are agents or admins now.
- Customers are never told about internal notes.

**The customer of the ticket**

| Type | When | Email |
|---|---|---|
| `TICKET_RESOLVED` | The team resolved it | yes |
| `TICKET_AUTO_CLOSED` | It closed by itself | no |
| `TICKET_CLOSED` | An admin closed it | yes |
| `TICKET_WAITING` | The team needs an answer | yes |
| `TEAM_REPLIED` | A public comment of the team | yes |
| `TICKET_IN_PROGRESS` | Somebody started working on it, or reopened it for them | no |
| `AGENT_ASSIGNED` | Somebody has the ticket now | no |
| `PRIORITY_RAISED` | A missed deadline raised the priority | no |

**The team**

| Type | When | Who | Email |
|---|---|---|---|
| `ASSIGNED_TO_YOU` | Somebody else gave them the ticket | assignee | yes |
| `CUSTOMER_ESCALATED` | The customer escalated it | assignee and all admins | yes |
| `DEADLINE_MISSED` | A deadline was missed | assignee; all admins when nobody has the ticket, or the assignee is disabled or left the team | yes |
| `TICKET_REOPENED` | It was reopened | assignee | yes |
| `CUSTOMER_REPLIED` | The customer commented | assignee | yes |
| `INTERNAL_NOTE` | A colleague added an internal note | assignee | no |

Everything else tells nobody: a new ticket, a customer's comment on a ticket that nobody has, a cancelled ticket, a ticket taken away from somebody, and changes of the category, the text or (by hand) the priority.

Emails have the same message, the title of the ticket and a link to it. The link has no token in it, so it only works for somebody who is signed in. If an email can't be sent, the notification is still in the app.

```bash
curl -s "http://localhost:8080/api/v1/notifications?unread=true" -H "Authorization: Bearer $TOKEN"
curl -s -X POST http://localhost:8080/api/v1/notifications/read-all -H "Authorization: Bearer $TOKEN"
```

## Reports

How the helpdesk is doing, for agents and admins. Customers get `403 FORBIDDEN`. Everything is counted at the moment of the request; nothing is stored.

### The period

Both reports take `from` and `to`, written like the times of the [ticket list](#get-apiv1tickets).

- `from` belongs to the period, `to` doesn't. November is `from=2026-11-01T00:00:00Z&to=2026-12-01T00:00:00Z`, and a ticket from midnight on 1 December counts for December only.
- Without `to` the period ends now. Without `from` it has 30 days: the UTC day in which it ends, up to that moment, and the 29 days before. So the default is today and the 29 days before.
- It can have at most 366 days.
- If it ends in the future, the numbers are those of now.

| Problem | Field and message (`400 VALIDATION_FAILED`) |
|---|---|
| The period ends before it starts | `from` "Must not be after to." |
| `from` is in the future and there is no `to` | `from` "Must not be in the future when to is left out." |
| More than 366 days | `from` "The period must not be longer than 366 days." |
| A date without time and time zone | that field, "Must be a date and time with a time zone, for example 2026-12-01T00:00:00Z." |
| An unknown interval (trend) | `interval` "Must be day or week." |
| A parameter is repeated | that field, "Must be sent only once." |

### GET /api/v1/reports/summary

```json
{
  "from": "2026-11-02T00:00:00Z",
  "to": "2026-11-09T00:00:00Z",
  "tickets": { "created": 18, "resolved": 8, "closed": 7, "cancelled": 3, "backlog": 11 },
  "byStatus": { "OPEN": 3, "IN_PROGRESS": 4, "WAITING_ON_CUSTOMER": 1, "RESOLVED": 3, "CLOSED": 7 },
  "byPriority": { "LOW": 4, "MEDIUM": 5, "HIGH": 6, "URGENT": 3 },
  "byCategory": [
    { "categoryId": 2, "name": "Billing / Fees", "count": 14 },
    { "categoryId": null, "name": "Uncategorised", "count": 4 }
  ],
  "firstResponseTime": { "count": 13, "averageMinutes": 267.7, "medianMinutes": 40.0 },
  "resolutionTime": { "count": 8, "averageMinutes": 1241.3, "medianMinutes": 540.0 },
  "sla": {
    "firstResponse": { "eligible": 15, "breached": 4, "breachedPercent": 26.7 },
    "resolution": { "eligible": 11, "breached": 5, "breachedPercent": 45.5 }
  },
  "escalations": { "byCustomers": 2, "bySystem": 4 },
  "current": { "active": 11, "unassigned": 4, "breached": 5 },
  "agents": [
    { "id": 3, "fullName": "Ravi Kumar", "open": 1, "inProgress": 1, "waitingOnCustomer": 1, "resolved": 4, "averageResolutionMinutes": 975.0 }
  ]
}
```

The parts look at different tickets:

| Part | Which tickets |
|---|---|
| `byStatus`, `byPriority`, `byCategory`, `sla` | **created** in the period, as they are now |
| `tickets`, `firstResponseTime`, `resolutionTime`, `escalations`, `resolved` of an agent | those to which it **happened** in the period, whenever they were created |
| `current`, and `open`, `inProgress`, `waitingOnCustomer` of an agent | as they are **now**, whatever the period |

**`tickets`**

| Field | Counts |
|---|---|
| `created` | `createdAt` is in the period |
| `resolved` | `resolvedAt` is in the period. Reopening clears `resolvedAt`, so a reopened ticket doesn't count until it is resolved again, and then with the new time |
| `closed` | `closedAt` is in the period: confirmed by the customer, closed by an admin, closed by itself or cancelled |
| `cancelled` | the part of `closed` that was never resolved, which means closed while it was `OPEN` |
| `backlog` | created before `to`, and not resolved or cancelled before `to` |

They add up: backlog at the start + `created` - `resolved` - `cancelled` = `backlog`. A ticket that was reopened counts as backlog for the whole time, also while it was resolved.

**`byStatus`, `byPriority`, `byCategory`** each add up to `created`. All statuses and priorities are always there. The categories are sorted by name: every active one, and inactive ones that have tickets in the period. The last entry is always `Uncategorised`, with `categoryId: null`.

**`firstResponseTime`, `resolutionTime`** count from `createdAt` to `firstRespondedAt` or `resolvedAt`, around the clock, in minutes with one decimal. `count` is the number of tickets behind the two times. If it is 0, both times are 0 as well, which means "nothing to measure", not "at once". Closing an `OPEN` ticket, which admins do with spam, sets `firstRespondedAt` too, but is no answer here.

- The **median** is the time in the middle: half of the tickets were faster, half slower. With an even number of tickets it lies halfway between the two in the middle.
- The **average** alone misleads, because one forgotten ticket can move it a lot. In the example twelve answers took between 5 minutes and 3 hours and one took two days. The average is 267.7 minutes, the median 40. A large gap between the two says: look for a few very slow tickets.

**`sla`** looks at both [deadlines](#deadlines-and-automatic-changes) separately.

- `eligible`: the deadline was met or missed. For the first response that means the ticket was answered (closing it is no answer), or has the mark `firstResponseBreached`. For the resolution: it is resolved or closed after a solution, or has the mark `resolutionBreached`.
- Not eligible: tickets that still have time, and tickets that were cancelled in time. The first response of a cancelled ticket counts if somebody answered before.
- `breached`: the eligible tickets with the mark. An unanswered ticket counts as soon as it gets its mark, normally within a minute after the deadline, and not only when somebody answers it.
- `breachedPercent`: `breached` of `eligible`, with one decimal. 0 when nothing is eligible.

For the last few days the percentage can look a little too good: a ticket solved quickly counts at once, one that will be late counts only from its deadline on.

**`escalations`** come from the [events](#events). `byCustomers` are the ones by customers, at most one per ticket. `bySystem` is how often a missed deadline raised a priority; a ticket can count more than once. Tickets from before the history existed have no events, so their escalations are missing.

**`current`**: `active` tickets are `OPEN`, `IN_PROGRESS` or `WAITING_ON_CUSTOMER`. `unassigned` and `breached` (one or both marks) are parts of it.

**`agents`**: every active agent and admin, sorted by name, also without any tickets. A ticket counts for the person who has it now, not for the one who clicked "resolve". Tickets of disabled or former colleagues and tickets that nobody has are in the totals only, so the sums over the list can be lower than `tickets.resolved` and `current.active`. `averageResolutionMinutes` is 0 when `resolved` is 0.

### GET /api/v1/reports/trend

What came in and what was finished, for a chart. `interval` is `day` (default) or `week`.

```json
{
  "from": "2026-11-02T00:00:00Z",
  "to": "2026-11-04T00:00:00Z",
  "interval": "day",
  "buckets": [
    { "from": "2026-11-02T00:00:00Z", "to": "2026-11-03T00:00:00Z", "created": 3, "resolved": 3, "cancelled": 0, "backlog": 4 },
    { "from": "2026-11-03T00:00:00Z", "to": "2026-11-04T00:00:00Z", "created": 3, "resolved": 3, "cancelled": 1, "backlog": 3 }
  ]
}
```

- There is a bucket for every day or week, with zeros when nothing happened.
- Days start at midnight **UTC**, which is 05:30 in India, and weeks on Monday. There is no option for another time zone yet.
- The first and the last bucket are cut off at `from` and `to`. So all buckets together give the same `created`, `resolved` and `cancelled` as the summary of the same period, and the last `backlog` is the one of the summary.
- `backlog` is the number at the end of the bucket.
- If `from` and `to` are the same moment, `buckets` is empty.

```bash
# The last 30 days
curl -s http://localhost:8080/api/v1/reports/summary -H "Authorization: Bearer $TOKEN"
# November, week by week
curl -s "http://localhost:8080/api/v1/reports/trend?from=2026-11-01T00:00:00Z&to=2026-12-01T00:00:00Z&interval=week" -H "Authorization: Bearer $TOKEN"
```
