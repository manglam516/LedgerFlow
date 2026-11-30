# REST API

Examples use simulated INR and dummy identities. Use the same-origin Nginx URL for local Compose, or the Vite proxy during host development. Application routes below are relative to `/api/v1`.

## Authentication and wallets

| Method and path | Access | Request and successful response |
|---|---|---|
| POST `/auth/register` | Public | JSON with `name`, `email`, `password`. Returns 201 with profile and provisions a wallet and ledger account. |
| POST `/auth/login` | Public with session header | JSON with `email`, `password`. Returns 200 with token envelope and refresh cookie. |
| POST `/auth/refresh` | Refresh cookie and session header | Empty body. Returns 200 with a new token envelope and replacement cookie, or 401 and clears an invalid cookie. |
| POST `/auth/logout` | Session header, refresh cookie if present | Empty body. Revokes the presented family and returns 204 with a clearing cookie. |
| GET `/users/me` | Bearer | Returns the caller's profile. |
| GET `/wallets/me` | Bearer | Returns wallet ID, balance, currency and timestamps. |
| GET `/wallets/me/balance` | Bearer | Returns `{"balancePaise":10050,"currency":"INR"}`. |

```json
{"name":"Alex Example","email":"alex@example.test","password":"dummy-example-only"}
```

Profile example for registration and `/users/me`:

```json
{"id":"10000000-0000-4000-8000-000000000001","name":"Alex Example","email":"alex@example.test","role":"USER","createdAt":"2026-11-30T10:00:00Z"}
```

Login and refresh return fields `accessToken` (JWT), `tokenType` (`Bearer`), `expiresIn` (seconds, 900 by default), and `user` (profile above). Send the access JWT as `Authorization: Bearer <access-token>`. Example token envelope with a placeholder credential:

```json
{"accessToken":"<access-token>","tokenType":"Bearer","expiresIn":900,"user":{"id":"10000000-0000-4000-8000-000000000001","name":"Alex Example","email":"alex@example.test","role":"USER","createdAt":"2026-11-30T10:00:00Z"}}
```

Use `X-LedgerFlow-Session: 1` for login, refresh, and logout. The browser Origin must equal the configured one when present. Cookie responses use `Cache-Control: no-store`. The cookie is scoped to `/api/v1/auth` with HttpOnly and SameSite=Strict. Secure follows runtime configuration and is mandatory in production.

Registration requires a nonblank name of up to 100 characters, a valid email up to 254 characters, and a nonblank password of 8–72 characters and at most 72 UTF-8 bytes. The server canonicalizes email and returns 409 for duplicate registration. Login returns 401 for invalid credentials, and session request policy failures return 403.

```json
{"id":"20000000-0000-4000-8000-000000000001","balancePaise":10050,"currency":"INR","createdAt":"2026-11-30T10:00:00Z","updatedAt":"2026-11-30T10:01:00Z"}
```

## Payments and history

| Method and path | Access | Request and successful response |
|---|---|---|
| POST `/top-ups` | Bearer | `{"amountPaise":10050,"currency":"INR"}`. Returns 201 receipt. |
| POST `/transfers` | Bearer | `{"amountPaise":2500,"currency":"INR","receiverWalletId":"20000000-0000-4000-8000-000000000002"}`. Returns 201 receipt. |
| POST `/transactions/{id}/reverse` | Admin bearer and current admin role | Empty body, original transaction UUID in path. Returns 201 reversal receipt. |
| GET `/transactions` | Bearer, caller's wallet | Returns paged history using optional filters below. |
| GET `/transactions/{id}` | Bearer, caller's wallet | Returns one history item. An unrelated or unknown transaction returns 404, including for admin callers. |

Paise must be a positive JSON integer through 9,223,372,036,854,775,807. Use an exact integer client representation. Currency is exactly `INR`. The bearer subject determines which wallet funds a transfer. Self-transfers return 400. An unknown recipient or reversal target returns 404. Insufficient funds or an overflowing wallet credit returns 422. A reversal of a reversal or an already reversed original returns 409 when using a new key.

All three payment writes require `Idempotency-Key`, 1–128 characters from `A–Z a–z 0–9 . _ : -`. Scope is the bearer subject and key. Matching valid requests return the saved 201 and exact response body, even after restart. Changing the operation or a fingerprinted field returns 409. Validation and business failures do not reserve a receipt. On a lost response, 429, or retryable 503, retry the original intent with the same key and payload. Respect `Retry-After` where present.

```json
{"transactionReference":"30000000-0000-4000-8000-000000000001","type":"TRANSFER","status":"COMPLETED","amountPaise":2500,"currency":"INR"}
```

Reversal receipts also include `originalTransactionReference`, the original transaction UUID.

History supports `type=TOP_UP|TRANSFER|REVERSAL`, `status=COMPLETED|REVERSED`, and ISO-8601 instant bounds `from` (inclusive), `to` (exclusive). If both bounds are set, `from` must precede `to`. Lists default to `page=0&size=20`, with a nonnegative page and size 1–100. Ordering is newest first with UUID as a tiebreaker. The envelope contains `items`, `page`, `size`, and `hasNext`. Example history item:

```json
{
  "id":"30000000-0000-4000-8000-000000000001",
  "type":"TRANSFER","status":"COMPLETED","amountPaise":2500,"currency":"INR",
  "createdAt":"2026-11-30T10:01:00Z",
  "debitWalletId":"20000000-0000-4000-8000-000000000001",
  "creditWalletId":"20000000-0000-4000-8000-000000000002",
  "senderName":"Alex Example","recipientName":"Jamie Example",
  "originalTransactionId":null,"reversalTransactionId":null
}
```

On the clearing side, wallet ID and name are null. Participant names reflect the current display names. An original becomes `REVERSED` when a linked reversal exists. Its immutable payment receipt still describes the original successful posting.

## Administration

Every route below requires the ADMIN bearer role and a current ADMIN role in PostgreSQL. A role mismatch returns 403. Directories use the same page envelope as history.

| Method and path | Optional filters and 200 response |
|---|---|
| GET `/admin/users` | `role=USER|ADMIN`, exact canonicalized `email`, `page`, `size`. Items are profiles. |
| GET `/admin/wallets` | `userId` UUID, nonnegative `minBalancePaise`, `page`, `size`. Items are wallet objects with a `userId` field. |
| GET `/admin/transactions` | Owner history filters plus optional `walletId`; without it, returns cross-wallet history. Items use the same transaction DTO. |
| GET `/admin/analytics` | All-time counts, wallet balance, and payment volume aggregates. |
| GET `/admin/reconciliation` | `page` and `size` page discrepancies; totals cover the full snapshot. A mismatch item has `walletId`, `storedPaise`, `ledgerPaise`, and `accountPresent`. |

```json
{"currency":"INR","totalUsers":2,"totalWallets":2,"totalWalletBalancePaise":10050,"totalTransactions":2,"topUps":{"count":1,"volumePaise":10050},"transfers":{"count":1,"volumePaise":2500},"reversals":{"count":0,"volumePaise":0},"grossPaymentVolumePaise":12550,"netPaymentVolumePaise":12550}
```

```json
{"checkedAt":"2026-11-30T10:02:00Z","walletsChecked":2,"discrepancyCount":0,"page":0,"size":20,"hasNext":false,"discrepancies":[]}
```

## Request limits and operational routes

- Invalid JSON, UUIDs, query parameters or headers can return 400. Missing or invalid bearer authentication returns 401. Oversized application POST bodies return 413 (8 KiB default). JSON errors may use `application/problem+json`. For example, a throttle returns `{"status":429,"title":"Too many requests"}` with `Retry-After` in whole seconds.
- Base defaults per one-minute window are 200 logins, 100 registrations, and 120 refreshes per direct peer IP. Payment operations share a 240-request bucket per authenticated subject. On-demand reconciliation defaults to 120 per subject. The production profile changes defaults. Throttling runs before payment handling and includes replays. See the [security guide](SECURITY.md) for configuration and trusted-proxy limitations.
- Direct backend `GET /actuator/health/liveness` and `GET /actuator/health/readiness` expose only status, such as `{"status":"UP"}`. Readiness checks PostgreSQL and can return 503. `GET /actuator/prometheus` requires the dedicated scrape bearer credential and returns Prometheus metrics. Nginx blocks the Actuator namespace. See the [monitoring guide](MONITORING.md).
