# LedgerFlow — project context
Updated 28 November 2026. See `docs/PROGRESS.md` for implementation and verification status.

## Goal and scope
An idempotent digital wallet/payments ledger portfolio project for SDE-1 interviews, especially payments engineering. Demonstrate duplicate-request safety, concurrent transfers, atomicity, auditability and recovery from partial failures. Simulated funds only; no real banking integration. One wallet per user, INR, self-service simulated top-ups. Admin can monitor users/wallets/transactions; no implicit permission to alter financial records. Build the core locally first; deployment is a later milestone, not a resume claim. Introduce frontend early once initial APIs exist.

## Requirements
- Register/login, profile, automatically provision one wallet per user, view own wallet and transaction history.
- Top up and transfer positive integer paise; reject self-transfers and insufficient funds. Authenticated identity determines sender. Clients cannot set balances directly.
- Financial changes must be atomic; completed operations have balanced, immutable ledger entries. Refunds/reversals create new transactions and opposite accounting entries instead of altering history.
- Idempotency scoped to authenticated user and key: identical retries return original result, different payload with same key rejected; handle simultaneous requests and in-progress cases. Persist enough information to replay the outcome.
- Admin read/monitor capabilities protected by authorization. Pagination for history. Later: reconciliation, reliable event publication, testing and observability.

## Architecture
```text
React + TypeScript (Vite)
        | REST / JSON
Spring Security -> Controller -> Service -> Repository (JPA/Hibernate)
                                 | transaction boundary
                              PostgreSQL
                  (wallets, transactions, ledger, idempotency)
                                 |
                    Outbox -> Kafka (later, if justified)
Redis (later, if justified; never financial source of truth)
```
Modular monolith: Auth, User, Wallet, Transaction, Ledger, Idempotency, Admin. Controllers handle HTTP and request validation; security layer handles authentication/authorization; services enforce business rules and coordinate transactions; repositories handle persistence. Service-layer `@Transactional` boundaries for financial operations. One deployable app avoids premature distributed transaction and network complexity while keeping modules cohesive and loosely coupled.

## Financial model
Store amounts as BIGINT paise (100.50 INR = 10050), never float/double; validate positive amounts and guard overflow. Wallet balance is a maintained projection for efficient reads, ledger is accounting source of truth; reconcile periodically. Transaction record describes business event, ledger entries describe accounting impact. A simple operation has two entries; total debit equals total credit for each completed transaction. From platform perspective, wallet accounts are liabilities: credit increases customer balance, debit decreases it. A simulated top-up debits the system funding/clearing account and credits the user wallet liability. The clearing account has an asset-side debit convention and represents simulated funding, with no external cash integration. A transfer debits the sender wallet and credits the receiver wallet. A full reversal creates a new linked transaction with opposite entries. Reconciliation computes a wallet liability as credits minus debits.

## Implemented user persistence
The user module groups `User`, `Role`, and `UserRepository` under `com.ledgerflow.user`. Flyway V1 defines `public.users`. Hibernate generates UUIDs before insertion. This uses larger indexes than numeric identities and lets Spring Data recognize new entities by their null ID.

The table requires a display name, a canonical lowercase email of up to 254 characters, an encoded password hash, a text role, and two timestamps. The role defaults to `USER` and allows `USER` and `ADMIN`. Text role names keep stored values independent of Java enum order and avoid introducing a PostgreSQL enum type. PostgreSQL supplies the `TIMESTAMPTZ` insert defaults, which Hibernate reads as `Instant`. Future write logic will set `updated_at`. A database trigger could centralize that behavior if there are multiple writers.

Both repository queries take canonical email values. An existence query gives callers early feedback, and the database unique constraint handles concurrent inserts. A case-insensitive index could preserve original casing, while canonical storage keeps lookups simple.

## Implemented registration and authentication
Registration accepts a display name, email, and password. The application strips email whitespace and lowercases using the root locale before validation and lookup. Registration assigns USER and uses the database unique constraint to handle concurrent requests. The auth API stores a BCrypt hash and returns a public profile DTO. Passwords have an eight-character minimum at registration and a 72-byte UTF-8 limit for BCrypt.

Login issues an HS256 JWT with the user UUID as subject, issuer, role, and expiration. The signing key comes from JWT_SECRET. JWT_TTL defaults to 15 minutes. Spring Security validates bearer tokens without an HTTP session and maps USER and ADMIN to authorities. Both roles can read their own profile and the admin route namespace requires ADMIN. Authorization uses the role at token issuance for the token's lifetime. Server-side sessions would support immediate revocation at the cost of tracking session state. A shared HS256 key fits the monolith. Asymmetric signing would let independent services validate tokens without access to the signing key. Refresh and logout were added in the Step 12 extension described below. Admin actions also check the current database role.

The Step 4 Maven suite passed on the existing PostgreSQL 17.12 instance with 10 tests. Authentication coverage includes exact, case-variant, and concurrent duplicate registration, input and credential validation, BCrypt storage and public responses, bearer token validation, and role enforcement. Fresh database bootstrap and CI remain unverified.

## Implemented wallet management
The wallet feature owns a UUID-keyed wallet with a unique foreign key to its user. Flyway V2 backfills existing users. PostgreSQL defaults wallets to zero paise and INR and checks both the nonnegative balance and fixed currency. It provides the creation and initial update timestamps. Registration writes the user and wallet in one transaction. The database rejects a second wallet for the same user and prevents deleting a user while their wallet exists.

The wallet and balance endpoints use the validated JWT subject as the owner ID. They return integer paise and currency, and the wallet response includes its ID and timestamps. A database trigger could enforce provisioning for future writers outside the application. The current service transaction keeps provisioning explicit and uses the same rollback boundary as registration. An independent wallet UUID gives the wallet its own identity. A shared user and wallet primary key would save an index and couple those identities.

The Step 5 Maven suite passed 15 tests on PostgreSQL 17.12. It verified both wallet constraints, atomic registration and rollback, owner-scoped API reads, and the backfill for two existing users in a rollback-only schema. Authentication and user repository regressions passed. CI remains unverified.

## Implemented double-entry ledger
Flyway V3 creates accounts, backfills one for each wallet, and seeds a single INR system clearing account. The unique wallet foreign key limits each wallet to one account, and a partial unique index limits clearing accounts to one. Registration provisions the user, wallet, and wallet account in one transaction. V4 adds immutable transaction headers with UUID, type, amount in BIGINT paise, INR, and creation time. The UUID identifies the posting. V5 adds append-only entries keyed by transaction and account. Each entry has its own UUID, direction, positive amount, INR, and creation time.

The internal posting service accepts one amount and a debit/credit account pair. For a top-up it requires clearing to wallet, and for a transfer it requires two distinct wallet accounts. It adjusts the wallet balances, inserts the header, and writes both entries in one transaction. A conditional row update prevents a debit below zero. PostgreSQL rejects BIGINT overflow and the transaction rolls back. A per-wallet read-only reconciliation query compares the stored balance with the exact signed sum of its postings and flags a missing account or a mismatch. Cash funding, periodic reconciliation, repair, and historical opening entries for unsupported out-of-band balances are outside this milestone.

A mid-flow rollback happens when an operation fails after some database changes have already been made. The database undoes those changes because they belong to the same transaction. In LedgerFlow, if the sender’s wallet is debited but the receiver’s credit fails, the sender’s debit is undone and no ledger entries are committed.

A row CHECK can validate the amount or currency on an individual row. A deferred PostgreSQL constraint trigger verifies that at commit each header has one debit and one credit on distinct accounts, both equal to the header amount. The unique transaction/direction key caps the row count at two. History triggers reject updates, deletes, and truncation of the entries and headers. Once posted, both direction slots are taken, so subsequent inserts cannot extend the pair. Full corrections use the REVERSAL transaction type and link to the original transaction. Normal SQL can still bypass application-only account routing and wallet projection updates. A privileged database owner can change or disable database rules. Reconciliation detects projection drift and does not repair it automatically.

A fixed pair makes the invariant straightforward and covers current posting types. Split postings for fees or taxes would require generalized line keys and a deferred check over debit and credit totals. Application validation alone would be more portable but would allow invalid direct inserts. PostgreSQL-specific triggers add a database-level check for ordinary SQL writes.

The Step 6 verification ran all 33 tests on a fresh, disposable PostgreSQL 17.12 instance. Flyway applied V1–V5. The suite exercised account provisioning and backfill, the single clearing account, paired postings and commit-time balance checks, invalid amounts and currencies, unknown accounts, rollback, history protections, reconciliation, and the existing regressions. The isolated run left no test transactions or entries. CI, reversal posting, scheduled reconciliation and repair, and production database role separation remain future work.

## Implemented simulated top-ups and transfers
`POST /api/v1/top-ups` accepts `amountPaise` and `currency`. `POST /api/v1/transfers` also requires `receiverWalletId`. Both accept positive JSON integers in the signed BIGINT range and the exact currency `INR`. The wallet funding or sending the payment is resolved from the validated JWT subject. The request cannot select the funding wallet. A top-up debits simulated clearing and credits the caller's wallet. A transfer posts between two different registered wallets.

The payment service finds the wallet accounts and delegates the posting to the existing ledger service. The transaction uses PostgreSQL's conditional balance update, which checks available funds as part of the debit and avoids a separate read-then-write balance check. Balance changes, the transaction header, and its two entries commit together. A database range error rolls them back. The ledger acquires wallet locks in a consistent order before running the guarded balance updates.

A successful request returns 201 with the immutable transaction UUID as `transactionReference`, plus type, status `COMPLETED`, amount, and currency. Only completed payments have a transaction record. Persisting pending or failed attempts would support an asynchronous workflow and require explicit state transitions and different persistence semantics. The API returns 400 for malformed inputs and self-transfers, 401 for missing or invalid authentication, 404 for an unavailable wallet, and 422 for insufficient funds or balance overflow. Internal failures use the default server error response. Both write endpoints require an Idempotency-Key.

A bearer token is a credential the client sends as `Authorization: Bearer <token>`. LedgerFlow returns a JWT at login. On protected requests, Spring Security checks the signature, issuer, expiry, and role, then exposes the user UUID from the subject. Payment routing uses that UUID to find the payer’s wallet. Anyone holding a valid token can use it until expiry, so it must be kept private.

Step 7 verification passed 46 tests on fresh, disposable PostgreSQL 17.12. It covered payer ownership, input and balance errors, transaction records and balanced entries, reconciliation, and rollback of a sender debit after receiver overflow. Flyway applied V1–V5. Only the clearing account remained after testing.

## Remaining schema draft (refine before implementation)
| Table | Intended fields and constraints |
|---|---|
| outbox_events | UUID PK, aggregate_id, event_type, payload JSONB, status, created_at; later |

Users have one wallet and wallets have one ledger account under the registration and migration flows. Ledger entries relate transactions to accounts. Completed idempotency records are scoped to users and reference their posted transactions.

## Implemented payment idempotency
Top-ups, transfers, and reversals require a case-sensitive `Idempotency-Key` of 1 to 128 characters using letters, digits, periods, underscores, colons, or hyphens. The unique scope is the authenticated user UUID and key across both operations. The versioned SHA-256 fingerprint includes the operation, integer paise, exact INR, and the canonical receiver wallet UUID for transfers. A reversal fingerprint includes the operation and original transaction UUID. JSON field order and equivalent UUID casing leave the fingerprint unchanged.

Flyway V6 adds a UUID-keyed record with the fingerprint, transaction reference, successful HTTP status, original JSON response text, and creation time. Text preserves the serialized response for replay. The service acquires the key with `INSERT … ON CONFLICT DO NOTHING` at READ COMMITTED. A competing transaction can see the committed winner through a separate SELECT after the insert waits. An identical retry returns the original 201 and JSON body. Reuse with a different valid request returns 409. A key acquisition that is still blocked after five seconds returns 503 with `Retry-After: 1` so the client can retry with the same key.

The claim, ledger posting, balance updates, and response all commit together. The database rejects a pending claim at commit. Validation and business failures are uncached. A failed posting or crash before commit rolls back the claim and financial changes once PostgreSQL ends the transaction. A crash or lost response after commit leaves the response available for replay. PostgreSQL coordinates competing keys and shares the ledger transaction. Redis would introduce cross-store coordination and recovery. The trade-offs are waiting on the database for a busy key and storing successful responses. Keys currently have no expiry. Any retention policy must account for the time clients may still retry.

Step 8 passed 52 Maven tests on fresh, disposable PostgreSQL 17.12 with V1–V6 applied. Live HTTP verification confirmed single-posting replay under contention, 409 conflicts, retry after a contended claim rolled back, and replay after a client disconnected before commit. Different keys generate separate payments even with the same payload. The development database was outside the run.

## Implemented wallet concurrency
A race occurs when concurrent payments depend on the same balance. For example, two debits can both think the same funds are available if they check before either writes. LedgerFlow uses pessimistic locking. PostgreSQL takes a row lock before the ledger validates and updates the balance. Optimistic locking would check a row version during the update and retry if another writer changed it. Optimistic locking can reduce waiting at low contention, while pessimistic locking keeps the balance check and posting predictable on shared wallets.

Every posting acquires the required wallet rows in ascending UUID order using `FOR NO KEY UPDATE`. A top-up locks only the credited wallet. A transfer locks both wallets before any balance updates, then runs the existing conditional debit and credit. The lock mode serializes balance writers and permits foreign-key key-share locks. Wallet rows remain locked until the transaction ends. The clearing account has no stored wallet balance and needs no wallet lock.

Payment attempts run at READ COMMITTED. Each statement sees committed data as of that statement, and the row locks keep competing writers from changing the wallet between acquisition and posting. The idempotency key is acquired first, so duplicate requests wait on the key without holding wallet locks. Replays take no wallet locks. Wallet balances, ledger entries, and the idempotency response share one transaction.

A deadlock occurs when two transactions each hold a lock the other needs. UUID ordering makes transfers take the same path through shared wallets in either direction. PostgreSQL can still report a deadlock involving other lock holders. The wallet phase uses a two-second timeout per lock wait. On PostgreSQL deadlock or lock-timeout errors, the HTTP payment path retries the entire transaction up to twice after short randomized delays. Retrying the whole transaction releases the old locks and reacquires the same key. Exhaustion returns 503 with `Retry-After: 1`. Business errors and idempotency-key timeouts retain their existing behavior. Busy wallets still serialize writes, and retries add latency under contention.

The 56-test Maven suite passed on fresh PostgreSQL 17.12 with V1–V6 applied. Three live HTTP rounds coordinated independent transactions through start barriers and observed database lock waits. They covered shared-wallet credits and debits, reciprocal transfers, duplicate-key replay, retry after lock timeout and forced deadlock, and rollback of a failing transfer alongside a successful one. The final totals were 138 transactions, 276 balanced entries, and 138 completed keys. Every wallet reconciled and no balance became negative. These tests establish correctness for the exercised scenarios. Sustained-load limits and production timeout tuning remain unmeasured.

## Implemented transaction history and full reversals
Authenticated callers can list their wallet's posting history at `GET /api/v1/transactions` and read details at `GET /api/v1/transactions/{id}`. The query resolves the wallet from the JWT and checks involvement through the ledger account. A transaction outside the caller's wallet is returned as 404, including for administrators. Lists accept `type`, `status`, `from` (inclusive), `to` (exclusive), `page`, and `size`. Dates are ISO-8601 instants. Pagination starts at page zero and returns `hasNext`, with size limited to 100. The order is newest first by timestamp and UUID. Offset pagination is simple for small histories. A cursor would avoid shifting page boundaries under concurrent inserts and large offsets.

An original's status is derived from whether a reversal exists. It is COMPLETED until reversed, then REVERSED. A reversal is itself COMPLETED. V7 adds a unique self-referencing original transaction ID, a covering index for ledger-account membership, and a timestamp and UUID index for ordered history. The ledger's existing unique transaction and direction key supports debit and credit lookups.

`POST /api/v1/transactions/{id}/reverse` requires an ADMIN token, a current ADMIN role in the database, and an Idempotency-Key. It reserves the single reversal slot, then posts the original amount with debit and credit accounts swapped. A top-up reversal debits the user's wallet and credits clearing. A transfer reversal debits the original recipient and credits the original sender. The existing row lock order and balance guard apply. The header, entries, balance changes, and saved response commit together. Missing originals return 404, a second reversal or reversal of a reversal returns 409, and insufficient funds or overflow returns 422. The unique original link is enforced in PostgreSQL and a deferred trigger also verifies the reversed accounts and full amount. The immutable original remains available in history.

Step 10 passed 61 Maven tests on fresh, disposable PostgreSQL 17.12. The suite verified scoped incoming and outgoing history, original entry preservation, and full transfer and top-up reversals. A live check upgraded populated V6 data and preserved exact replay. Two concurrent different-key requests for the same original returned one 201 and one 409. A reversal and concurrent top-up both posted, and an overflowing reversal rolled back alongside another successful payment before a same-key retry succeeded. The live run ended with 11 postings and 22 entries, and balances reconciled. Offset pagination can shift under concurrent writes, and only full reversals are supported.

## Implemented admin reporting and reconciliation
The read-only `/api/v1/admin` endpoints require both an ADMIN JWT and a current ADMIN role in PostgreSQL. User projections select only ID, display name, email, role, and creation time. No admin response selects password hashes, signing secrets, or tokens.

- `GET /users` filters by role and exact canonical email. `GET /wallets` filters by user ID and minimum balance in paise. Both sort by creation time and UUID descending.
- `GET /transactions` reuses the history posting projection and derived status. Administrators can view all postings or filter by wallet UUID, type, status, and date range. List endpoints use zero-based pages, sizes from 1 to 100, and `hasNext`.
- `GET /analytics` aggregates all-time counts and exact paise totals in one SQL statement. Total transactions include reversals. Per-type volumes count each posting once. Gross payment volume is top-up plus transfer volume, including payments that were later reversed. Net payment volume subtracts reversal amounts. These volumes measure payment activity. The sum of current wallet balances separately measures the stored wallet liabilities.
- `GET /reconciliation` returns the snapshot timestamp, wallets checked, discrepancy count, and a UUID-sorted page of affected wallets. Each detail shows stored paise, ledger credits minus debits, and whether the wallet has an account. A missing account is a discrepancy even when both balances are zero.

The reconciliation query computes ledger totals in PostgreSQL and reads its summary and page in a single MVCC statement snapshot. A payment that commits during the query cannot expose a balance from one version and entries from another. This avoids holding locks against payment writers. Separate page requests take separate snapshots. A multi-query report could instead use a read-only REPEATABLE READ transaction, at the cost of a longer-lived snapshot. The application receives only a bounded page, but the database still scans the relevant wallet and ledger data for each full reconciliation.

Spring Scheduling runs reconciliation when `RECONCILIATION_ENABLED=true`. It defaults to disabled. `RECONCILIATION_INITIAL_DELAY` defaults to `PT1M` and `RECONCILIATION_FIXED_DELAY` defaults to `PT15M`. Each run logs structured counts. Authorized admins can view discrepancy details through the API. Fixed delay starts after the preceding run finishes. Each enabled application process schedules its own job. There is no automatic repair or financial write.

Step 11 passed 65 Maven tests on fresh, disposable PostgreSQL 17.12. The suite verified API access, paging, sorting, filtering, reversal analytics, exact totals above BIGINT, and credential exclusions. Live checks confirmed on-demand reporting runs with scheduling disabled, the opt-in environment settings start repeated checks, and a payment paused after uncommitted balance changes does not cause a false discrepancy. The scheduled and on-demand checks both reported injected drift without writing balances, transactions, or entries. Scan cost on large ledgers and coordinating the schedule across multiple instances remain open.

## Remaining REST API drafts
Profile updates and top-up and transfer-specific reads remain planned. Partial refunds and automatic repair remain outside the current scope.

## Implemented frontend
`frontend/` contains the React wallet and admin application. Vite proxies same-origin requests to Spring Boot using `LEDGERFLOW_API_TARGET`. The browser sends bearer credentials held in memory and uses the current profile for route visibility. Spring retains authorization control.

The client converts decimal INR input to integer paise using `BigInt` and lossless JSON. Confirmed top-ups, transfers, and reversals save a request and key in tab-scoped session storage until a confirmed success or definitive rejection. A retry uses the original key and payload. A client-side submission lock complements the server's idempotency guarantee. The chart uses transaction counts while monetary totals appear in exact formatted text.

The frontend uses ESLint with TypeScript and React Hooks rules, Node's test runner for money and HTTP serialization, and Playwright for browser workflows through the same proxy and real Spring APIs. The Node tests run quickly in isolation and the browser suite verifies routing, rendering, and error recovery across the full stack. Browser verification needs a separate PostgreSQL database and a short JWT lifetime to test expiry. The development database is outside the test harness.

## Transaction participants and persistent sessions

Transaction details show the current display names, joined through each ledger account's wallet and user. The history and admin projections still use a single SQL statement. Copying names into each posting would preserve a historical name snapshot and add redundant personal data to immutable records. With joins, renaming a profile changes the display in historical transactions. System clearing has no person or wallet ID. A reversal displays participants in the order of its own debit and credit.

Access JWTs authorize existing bearer-only API routes for at most 15 minutes. V8 adds refresh families with an absolute expiry (seven days by default) and token rows containing SHA-256 digests of 256-bit random opaque credentials. The credentials' entropy makes fast hashing appropriate. JWT refresh tokens could carry metadata, but enforcing revocation and reuse detection would still require server-side state. A family row lock serializes changes. Rotation consumes the old credential and inserts its successor in one transaction. Presenting a consumed credential revokes the family, including the successor. Consumed hashes must remain until family expiry for detection. Automated cleanup of expired families is pending.

`POST /api/v1/auth/login` and `/refresh` return the access JWT and current public profile. A host-only, HttpOnly, SameSite=Strict cookie scoped to `/api/v1/auth` carries the refresh credential. Secure is enabled by default and can be disabled for local loopback HTTP. Login, refresh and logout require `X-LedgerFlow-Session: 1`. An Origin, when present, must match `LEDGERFLOW_BROWSER_ORIGIN`. Credentialed CORS permits the configured origin and required headers for auth POST requests. The cookie keeps the credential out of script-readable storage. XSS can still act through the application or read the active access token, so HttpOnly and CSRF controls address different threats.

React restores sessions through the cookie, waits before rendering protected routes, and offers retry when restoration encounters a temporary failure. An Axios interceptor coalesces refreshes within a tab and replays a rejected API request once with the original serialized body and idempotency key. Web Locks serialize login, refresh and logout across tabs on the same origin. Tabs coordinate session changes using a random marker in local storage that contains no credentials. This coordination requires HTTPS or loopback and Web Locks support. A rotation that commits before the browser receives its new cookie can require another sign-in under strict reuse detection. Logout revokes refresh access and clears the browser state. An already issued bearer can remain valid until expiration. Pending payment retry records are separate from auth state and remain scoped to the same user and tab to avoid duplicate posting after a later sign-in.

Final verification measured two SELECTs per history request at both tested page sizes in each scope, including the caller wallet or admin role lookup. The expired-token payment test verified a single exact wallet credit, one idempotency claim, and one balanced pair of entries. A separate populated V7 database upgraded to V8 with matching snapshots of the existing tables and byte-identical replay of a prior transfer.

## Technology decisions and alternatives
| Choice | Purpose and rationale / trade-off |
|---|---|
| Java 21 target + Spring Boot | Typed JVM backend and integrated web/data/security tooling; chosen over assembling separate libraries or Node/Python for Java backend learning and interview relevance. JVM/framework overhead accepted. Local Java 25 runtime observed. |
| Maven Wrapper | Repeatable builds and dependencies; Maven over Gradle for familiar declarative POM and simplicity; wrapper avoids global Maven requirement. |
| Spring MVC | REST endpoints with straightforward synchronous request model; reactive stack unnecessary for initial workload. |
| Spring Security + Validation | Security filters validate bearer tokens and enforce route policies. Bean Validation checks request DTOs. Role claims remain valid until token expiry. |
| PostgreSQL 17 | ACID, locks, constraints, rich SQL, JSONB, open source. MySQL is viable; PostgreSQL chosen for richer SQL/constraint features. Oracle/SQL Server add licensing/operational considerations; SQLite has limited concurrent writes. |
| JPA/Hibernate + JDBC + HikariCP | ORM/repositories reduce boilerplate; JDBC driver connects, Hikari pools connections. Raw JDBC offers more control but more boilerplate; use explicit SQL where correctness/performance requires it. Watch generated queries. |
| Flyway | Versioned SQL migrations over Hibernate auto-update; explicit reproducible schema changes; Hibernate validates instead of owning DDL. SQL migrations are database-specific. |
| UUID + BIGINT paise | Independent identifiers and exact integer money; UUID indexes larger than sequential IDs; fixed paise simpler than decimal for INR-only scope, requires overflow checks. |
| Double-entry + cached wallet balance | Accounting auditability plus fast reads over transaction records alone or recomputation on each read; extra writes and reconciliation required. |
| Docker Compose | Reproducible isolated local PostgreSQL over native installation; persistent volume preserves data; container overhead accepted. |
| Shared local database settings | Compose and Spring Boot use the same three environment variables. Compose reads the ignored local `.env` for substitution. Spring Boot receives explicitly exported variables or IntelliJ run configuration values. This adds a launch step and keeps passwords out of shared configuration. |
| IntelliJ IDEA | Java/Maven navigation and debugging over extension-based VS Code setup; either works. |
| React + TypeScript | Reusable forms, tables, and dialogs with typed API contracts. Vanilla HTML, CSS, and JavaScript reduce build overhead and require more manual UI and state synchronization. |
| Redis (conditional) | Cache/rate limiting when needed, not financial truth; avoid until justified versus PostgreSQL-only solution. |
| Kafka + transactional outbox (conditional) | Reliable async event publication; outbox closes DB/event dual-write gap, consumers still need deduplication; extra complexity over synchronous processing. |
| JUnit + Testcontainers PostgreSQL 17 | Spring Boot tests share one disposable PostgreSQL instance per test JVM. Repository tests roll back and commit-level tests use deliberate fixtures and cleanup. Real PostgreSQL exercises migrations, deferred triggers and database locks. Docker startup adds overhead. |
| Git/GitHub with CI and cloud planned | Version control, CI and eventual deployment; local correctness first; cloud provider not selected. |

## Testing and reliability

Backend integration tests run with a shared disposable Testcontainers PostgreSQL 17 database. Flyway and Spring receive container connection properties from the test fixture. Browser, load, and recovery runs use separate disposable PostgreSQL instances and the real application on loopback. Each live run ends with a read-only SQL audit of the journal, wallet projections, receipt links, and Flyway history.

JaCoCo measures Java line and branch coverage. Node V8 coverage currently measures `api.ts`, while Playwright verifies Chromium behavior. The Python harness measures synchronized local bursts with no extra runtime dependencies. k6 offers more control over arrival rates and sustained reporting for future capacity testing. See the [testing guide](TESTING.md) for commands, methodology and limitations.

Step 13 passed 73 backend tests, 9 frontend unit tests, and 10 Chromium scenarios. Fresh Flyway V1–V8 initialization and the financial audit passed after both load runs and all three recovery runs. JaCoCo measured 90.55% lines and 73.33% branches. The separate `api.ts` report measured 95.51% lines and 80.95% branches. See the [progress log](PROGRESS.md#step-13--comprehensive-testing-and-reliability-verification--30-november-2026) for the measured bursts and scope limits.

## Security and observability

The development and production profiles share the existing authorization, idempotency and schema contracts. The production profile validates HTTPS, Secure cookies, PostgreSQL TLS and signing-key configuration. Local request budgets bound password hashing, session churn, payment submissions and reconciliation reads. The limiter rejects before controller work and keeps no per-payment keys. Actuator exposes minimal probes and a dedicated-token Prometheus scrape route. An optional local Compose stack provisions Prometheus and Grafana. Payment counters distinguish committed writes from replay. ECS JSON audit events correlate security and administrative decisions with server-generated request IDs. The [security guide](SECURITY.md) describes configuration and the reverse-proxy, per-instance and key-rotation trade-offs.

## Container delivery

Separate multi-stage images serve Spring Boot on Java 21 and the React build through unprivileged Nginx. Browser requests remain same-origin. A separate Compose project keeps the backend and PostgreSQL off host ports and retains its own volume. GitHub Actions tests and scans Linux AMD64 images, transfers checksummed archives, and publishes commit-versioned packages after successful checks on `main`. The publishing job checks each registry manifest against its tested image config. See the [container guide](CONTAINERS.md) for the local and release workflows.

## Roadmap
1. Requirements (complete initial baseline).
2. System design (initial draft complete; refine as needed).
3. Backend: setup, user persistence, registration, authentication, wallet provisioning and reads, the internal ledger foundation, idempotent top-up and transfer APIs, wallet concurrency control, transaction history, full reversals, admin reporting, and reconciliation are complete.
4. Advanced backend: partial refunds and operational reconciliation improvements. Defer Redis until measured caching or rate-limiting demand, Kafka until a concrete event-streaming need, and the transactional outbox until there is a reliability requirement for publishing committed database changes.
5. Frontend: wallet flows and admin operations implemented and verified locally.
6. Testing: incremental throughout; final integration/concurrency/failure checks.
7. Deployment: optional later cloud/CI work; no deployment claim until verified.
8. Documentation/interview prep: ongoing, final README and decision summaries.

Existing human-readable reference documents: `docs/LedgerFlow_Engineering_Blueprint.pdf` and `docs/LedgerFlow_Technology_Guide.pdf`. This Markdown context is derived from the established conversation and initial design; reconcile actual files and evolving decisions with the user.
