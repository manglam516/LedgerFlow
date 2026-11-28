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
React + TypeScript (planned)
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
Store amounts as BIGINT paise (100.50 INR = 10050), never float/double; validate positive amounts and guard overflow. Wallet balance is a maintained projection for efficient reads, ledger is accounting source of truth; reconcile periodically. Transaction record describes business event, ledger entries describe accounting impact. A simple operation has two entries; total debit equals total credit for each completed transaction. From platform perspective, wallet accounts are liabilities: credit increases customer balance, debit decreases it. Top-up: debit platform funding/clearing account, credit user wallet account. Transfer: debit sender wallet, credit recipient wallet. Reversal: new opposite entries. Finalize clearing-account classification and reconciliation convention before implementing ledger. Balanced entries alone do not guarantee correctness (wrong accounts/amounts can still balance).

## Implemented user persistence
The user module groups `User`, `Role`, and `UserRepository` under `com.ledgerflow.user`. Flyway V1 defines `public.users`. Hibernate generates UUIDs before insertion. This uses larger indexes than numeric identities and lets Spring Data recognize new entities by their null ID.

The table requires a display name, a canonical lowercase email of up to 254 characters, an encoded password hash, a text role, and two timestamps. The role defaults to `USER` and allows `USER` and `ADMIN`. Text role names keep stored values independent of Java enum order and avoid introducing a PostgreSQL enum type. PostgreSQL supplies the `TIMESTAMPTZ` insert defaults, which Hibernate reads as `Instant`. Future write logic will set `updated_at`. A database trigger could centralize that behavior if there are multiple writers.

Both repository queries take canonical email values. An existence query gives callers early feedback, and the database unique constraint handles concurrent inserts. A case-insensitive index could preserve original casing, while canonical storage keeps lookups simple.

## Implemented registration and authentication
Registration accepts a display name, email, and password. The application strips email whitespace and lowercases using the root locale before validation and lookup. Registration assigns USER and uses the database unique constraint to handle concurrent requests. The auth API stores a BCrypt hash and returns a public profile DTO. Passwords have an eight-character minimum at registration and a 72-byte UTF-8 limit for BCrypt.

Login issues an HS256 JWT with the user UUID as subject, issuer, role, and expiration. The signing key comes from JWT_SECRET. JWT_TTL defaults to 15 minutes. Spring Security validates bearer tokens without an HTTP session and maps USER and ADMIN to authorities. Both roles can read their own profile and the admin route namespace requires ADMIN. Authorization uses the role at token issuance for the token's lifetime. Server-side sessions would support immediate revocation at the cost of tracking session state. A shared HS256 key fits the monolith. Asymmetric signing would let independent services validate tokens without access to the signing key. Refresh, revocation, and admin business endpoints are future work.

The Step 4 Maven suite passed on the existing PostgreSQL 17.12 instance with 10 tests. Authentication coverage includes exact, case-variant, and concurrent duplicate registration, input and credential validation, BCrypt storage and public responses, bearer token validation, and role enforcement. Fresh database bootstrap and CI remain unverified.

## Implemented wallet management
The wallet feature owns a UUID-keyed wallet with a unique foreign key to its user. Flyway V2 backfills existing users. PostgreSQL defaults wallets to zero paise and INR and checks both the nonnegative balance and fixed currency. It provides the creation and initial update timestamps. Registration writes the user and wallet in one transaction. The database rejects a second wallet for the same user and prevents deleting a user while their wallet exists.

The wallet and balance endpoints use the validated JWT subject as the owner ID. They return integer paise and currency, and the wallet response includes its ID and timestamps. A database trigger could enforce provisioning for future writers outside the application. The current service transaction keeps provisioning explicit and uses the same rollback boundary as registration. An independent wallet UUID gives the wallet its own identity. A shared user and wallet primary key would save an index and couple those identities.

The Step 5 Maven suite passed 15 tests on PostgreSQL 17.12. It verified both wallet constraints, atomic registration and rollback, owner-scoped API reads, and the backfill for two existing users in a rollback-only schema. Authentication and user repository regressions passed. A full fresh-instance bootstrap and CI remain unverified.

## Remaining schema draft (refine before implementation)
| Table | Intended fields and constraints |
|---|---|
| accounts | UUID PK, nullable wallet_id FK (system accounts), unique account_code, account_type (WALLET/CLEARING), currency; at most one account per wallet |
| transactions | UUID PK, unique reference, type (TOP_UP/TRANSFER/REFUND), status, nullable sender_wallet_id/receiver_wallet_id FKs, amount, currency, timestamps |
| ledger_entries | UUID PK, transaction_id/account_id FKs, DEBIT/CREDIT, positive amount, created_at; append-only |
| idempotency_records | UUID PK, user_id FK, idempotency_key, request_hash, nullable transaction_id FK, response_status, response_body JSONB, created_at; unique (user_id,idempotency_key) |
| outbox_events | UUID PK, aggregate_id, event_type, payload JSONB, status, created_at; later |

Users 1:1 wallets; wallets 1:1 wallet accounts; system accounts have no wallet; transactions reference sender/receiver wallets and have multiple entries; accounts have multiple entries; users have multiple idempotency records. These remaining tables are planned. Cross-row balancing cannot be enforced by a simple CHECK constraint; design transactional enforcement and reconciliation. Decide foreign key behavior, constraints, and indexes as each remaining migration is developed. Do not assume failed-operation persistence semantics are finalized.

## Idempotency and concurrency
A check-then-insert alone is racy: two requests can both observe absence. Use database uniqueness and safe conflict handling, request fingerprints, explicit outcome/replay semantics, and atomic linkage to financial changes. PostgreSQL uniqueness violations may abort the active transaction, so plan conflict handling carefully (e.g., ON CONFLICT or separate transaction boundaries as appropriate). Lock/update wallets safely, choose consistent lock ordering to reduce deadlocks, and test rollback and concurrent requests. Exact strategy is not finalized; do not introduce Redis as the authority for deduplication.

## Draft REST API
Base `/api/v1`: POST `/auth/register`, `/auth/login`, `/auth/refresh` (refresh design pending); GET/PATCH `/users/me`; GET `/wallets/me`, `/wallets/me/balance`; POST `/top-ups`, GET `/top-ups/{id}`; POST `/transfers`, GET `/transfers/{id}`, GET `/transfers`; GET `/transactions`, `/transactions/{id}`; GET `/admin/users`, `/admin/transactions`, `/admin/analytics`. Mutating payment requests use Idempotency-Key, amount in paise, currency, receiverWalletId where applicable; authenticated sender, not client-provided sender. Registration, login, and the user and wallet GET endpoints are implemented. The GET endpoints require bearer JWT authentication. The remaining API contracts are drafts. HTTP 200/201, 400, 401, 403, 404, 409, optional 422, 429, 500 as appropriate.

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
| React + TypeScript (planned) | Component UI and typed API contracts; added frontend build complexity, no frontend framework needed until core APIs. |
| Redis (conditional) | Cache/rate limiting when needed, not financial truth; avoid until justified versus PostgreSQL-only solution. |
| Kafka + transactional outbox (conditional) | Reliable async event publication; outbox closes DB/event dual-write gap, consumers still need deduplication; extra complexity over synchronous processing. |
| JUnit + local PostgreSQL | Spring Boot integration tests use the existing Compose database. Repository tests roll back and auth API tests remove their own fixtures. This exercises PostgreSQL constraints and requires a running local database. Mockito and Testcontainers remain planned. |
| Git/GitHub with CI and cloud planned | Version control, CI and eventual deployment; local correctness first; cloud provider not selected. |

## Roadmap
1. Requirements (complete initial baseline).
2. System design (initial draft complete; refine as needed).
3. Backend: setup, user persistence, registration, authentication, and wallet provisioning and reads complete. Next is ledger design, followed by top-up/transfer, idempotency, and concurrency work.
4. Advanced backend: reversals, reconciliation, outbox/events/cache if justified.
5. Frontend: begin early after basic APIs, expand alongside backend.
6. Testing: incremental throughout; final integration/concurrency/failure checks.
7. Deployment: optional later cloud/CI work; no deployment claim until verified.
8. Documentation/interview prep: ongoing, final README and decision summaries.

Existing human-readable reference documents: `docs/LedgerFlow_Engineering_Blueprint.pdf` and `docs/LedgerFlow_Technology_Guide.pdf`. This Markdown context is derived from the established conversation and initial design; reconcile actual files and evolving decisions with the user.
