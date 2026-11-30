# LedgerFlow architecture

[System overview](../README.md#architecture) · [API](API.md) · [Security](SECURITY.md) · [Containers](CONTAINERS.md) · [Monitoring](MONITORING.md)

## Runtime and modules

Nginx serves the React SPA and proxies same-origin API requests. Spring Boot is a package-by-feature modular monolith. Controllers validate inputs and translate HTTP requests. Services own authorization and transaction boundaries. Repositories use JPA and targeted PostgreSQL SQL for projections, locking, and atomic claims.

| Package | Responsibility |
|---|---|
| `auth`, `user` | Registration, credentials, token lifecycle, current profile and roles |
| `wallet` | Provisioning, balance reads and guarded projection updates |
| `payment`, `idempotency` | Payment orchestration, retries, request identity and receipt replay |
| `ledger` | Accounts, postings, reversals and reconciliation |
| `transaction`, `admin` | Owner-scoped history and operations views |
| `observability` | Request correlation and audit events |

## Database relationships

```mermaid
erDiagram
    USERS ||--o| WALLETS : owns
    WALLETS o|--o| ACCOUNTS : links
    ACCOUNTS ||--o{ LEDGER_ENTRIES : receives
    TRANSACTIONS ||--|{ LEDGER_ENTRIES : contains
    TRANSACTIONS o|--o| TRANSACTIONS : reverses
    USERS ||--o{ IDEMPOTENCY_RECORDS : scopes
    TRANSACTIONS ||--o| IDEMPOTENCY_RECORDS : has_receipt
    USERS ||--o{ REFRESH_SESSION_FAMILIES : owns
    REFRESH_SESSION_FAMILIES ||--o{ REFRESH_SESSION_TOKENS : rotates
```

The unique foreign keys permit at most one wallet per user and at most one wallet account per wallet. Registration creates both in one transaction. The seeded system clearing account has no wallet. A committed idempotency receipt references exactly one transaction, and a transaction can have at most one receipt. Each committed transaction has exactly one debit and one credit on distinct accounts, matching its header amount. Flyway V1–V8 creates the schema and enforces the foreign keys, uniqueness, nonnegative wallet projection and deferred posting checks. History triggers protect posting headers and entries.

## Registration and browser sessions

```mermaid
sequenceDiagram
    participant B as Browser
    participant A as Auth service
    participant D as PostgreSQL
    B->>A: Register with name, email and password
    A->>A: Normalize email and hash with BCrypt
    A->>D: Insert USER, zero-balance wallet and wallet account
    D-->>A: Commit all three
    A-->>B: 201 public profile
    B->>A: Login with credentials and session header
    A->>D: Store refresh family and token hash
    A-->>B: Access JWT and HttpOnly refresh cookie
    B->>A: Refresh with cookie and session header
    A->>D: Lock family, consume token, store replacement hash
    A-->>B: New access JWT and replacement cookie
    B->>A: Logout with cookie and session header
    A->>D: Revoke refresh family
    A-->>B: 204 and clear cookie
```

Reuse of a consumed token revokes its family. A cleanup job removes expired families in bounded batches. Previously issued JWTs may remain usable until expiration. Admin requests also verify the stored role. Axios keeps the access token in memory, coalesces refreshes, and replays once on authorization failure. Web Locks coordinate session mutations across tabs.

## Payment, retry and accounting flow

```mermaid
sequenceDiagram
    participant C as API client
    participant P as Payment service
    participant D as PostgreSQL
    C->>P: Bearer JWT, idempotency key and payment request
    P->>D: Claim user/key in a READ COMMITTED transaction
    alt Existing key
      D-->>P: Saved fingerprint and receipt
      P-->>C: Original 201/body or 409 on mismatch
    else New claim
      alt Top-up
        P->>D: Lock caller wallet and credit projection
        P->>D: Debit clearing and credit caller wallet account
      else Transfer
        P->>D: Lock both wallets by ascending UUID
        P->>D: Guarded sender debit and recipient credit
        P->>D: Debit sender and credit recipient wallet account
      end
      P->>D: Store successful status and response bytes
      D-->>P: Commit validates the journal pair
      P-->>C: 201 receipt
    end
```

A payment fingerprint hashes validated business fields and the operation. A concurrent insert for the same user/key waits on the unique key, then reads the committed winner in a separate statement. Locking the key first means a replay never takes wallet locks. Wallet locks use `FOR NO KEY UPDATE`. Ordering prevents opposite transfers from acquiring the same rows in conflicting order. The conditional debit and the schema check prevent a negative balance. Overflow or insufficient funds rolls back the claim and all financial changes. The HTTP layer retries selected PostgreSQL lock errors in fresh transactions and returns a retry hint when exhausted.

Reversal uses the same idempotency path and additionally checks the current admin role. It loads the original posting, reserves the reversal by inserting its linked header, then locks the affected wallets and applies the opposite balance changes and entries. A unique original transaction reference prevents concurrent reversals from both committing. A credit recipient must still have sufficient funds for the reverse debit. The original status is derived from the presence of the reversal.

```mermaid
sequenceDiagram
    participant A as Admin browser
    participant P as Payment and ledger services
    participant D as PostgreSQL
    A->>P: Reverse original UUID with idempotency key
    P->>D: Verify current admin role and acquire claim
    P->>D: Read original posting and insert unique reversal header
    P->>D: Lock affected wallets in order
    P->>D: Apply reverse balance changes and insert journal pair
    P->>D: Save reversal receipt
    D-->>P: Commit with unique original reference
    P-->>A: 201 reversal receipt
```

## Reconciliation, monitoring and delivery

The admin endpoint compares each wallet projection with the liability account's credits minus debits, using one consistent read snapshot for totals and discrepancies. The optional scheduler calls reconciliation and logs summary counts. Detailed discrepancies remain behind admin authorization. Repair is a separate operational decision.

```mermaid
flowchart LR
    Boot["Spring Boot + Micrometer"] --> Metrics["Restricted Actuator metrics"]
    Prometheus -->|"Private scrape with dedicated bearer token"| Metrics
    Grafana -->|"Provisioned datasource"| Prometheus
    Boot --> Logs["ECS JSON logs with request IDs and audit events"]
    Source["Pull request / main push"] --> Checks["Tests, dependency checks, image builds"]
    Checks --> Images["Chromium through Nginx and Trivy"]
    Images -->|"Successful main push only"| GHCR["Publish checked archives to GHCR"]
```

## Engineering decisions

| Choice | Alternative and trade-off |
|---|---|
| Modular monolith | Microservices add independent scaling and deployment, alongside network failures and cross-service consistency. One process keeps the posting boundary simple. |
| PostgreSQL | A document store would change the integrity model. PostgreSQL provides constraints, exact aggregation, row locks, and a single durable commit. PostgreSQL-specific SQL reduces portability. |
| Double-entry journal | A transaction log alone describes the operation. Debit and credit postings show which accounts moved and support reconstruction independently of wallet balances. |
| Integer paise | Floating point risks rounding drift. Fixed minor units make the arithmetic exact within BIGINT range. Supporting currencies with different scales would require a currency model. |
| Database-backed idempotency | Redis provides fast coordination but would create a second consistency boundary. The unique claim and receipt commit with the ledger, trading storage and waiting for atomicity. |
| Pessimistic locking | Optimistic versions could reduce waiting under low contention and would require more retry logic for hot wallets. Ordered row locks serialize competing balance changes. |
| JWT access and opaque refresh | Server-side access sessions favor immediate revocation. Short-lived signed access tokens avoid a session lookup for ordinary requests, while stored refresh families enable rotation and revocation. |
| React and TypeScript | Vanilla JavaScript reduces build dependencies. React shares UI and session state across views, and TypeScript describes DTO shapes. Exact monetary JSON uses lossless parsing and BigInt. |
| Testcontainers | An in-memory database offers quicker setup. Real PostgreSQL exercises native SQL, Flyway migrations, constraints, and transaction behavior. Docker is a test prerequisite. |
| Bounded instance-local throttles | A distributed limiter would coordinate replicas and add a network dependency. Fixed windows and bounded local state fit a single instance and reset on restart. |
| Prometheus and Grafana | Logs alone can answer individual-event questions. Scraped aggregates expose trends, and a provisioned dashboard makes them inspectable. Monitoring remains optional. |
| Docker and GitHub Actions | Host-only setup has fewer layers. Containers and CI reproducibly verify the runtime path and publish commit-versioned artifacts. |
| Deferred infrastructure | Redis could support distributed throttling, Kafka could carry durable events via an outbox, and Kubernetes could coordinate a larger deployment. Each adds operations work. Cloud rollout, certificates and deployment-edge verification are deferred. |
