# LedgerFlow interview guide

## 30-second introduction

I built a simulated INR wallet to explore what happens when payment requests race, get retried, or lose their responses. LedgerFlow commits wallet balances, double-entry postings, and the idempotent response in one PostgreSQL transaction. A React frontend supports wallet and admin workflows. The application runs locally with Docker Compose and has automated database, browser, and image verification.

## Two-minute explanation

Users register and automatically receive a wallet and ledger account. A top-up credits the wallet against simulated clearing. A transfer debits the sender and credits the recipient. Each posting appends a header and two balanced entries. Balances use integer paise, and reconciliation independently reconstructs them from the ledger.

Payment writes require an idempotency key. A unique user/key claim coordinates retries before any wallet lock is taken. A matching retry returns the stored receipt. A mismatched request fails. Transfers lock wallet rows in UUID order and use a conditional debit, so competing withdrawals cannot both spend the same funds. Administrators correct mistakes by appending a linked reversal.

Spring Boot handles auth and payments in one modular monolith. The browser keeps a short-lived access JWT in memory and restores sessions from a rotating HttpOnly refresh cookie. PostgreSQL keeps hashed refresh token records. GitHub Actions verifies tests, real browser flows through Nginx, and image scans, then publishes the checked Linux AMD64 images on a successful main run. The project runs locally, and cloud rollout is deferred.

## Code walkthrough

1. Start with `AuthService.register`. It normalizes the email and provisions the user, wallet, and wallet account within one transaction.
2. Follow `PaymentController` → `PaymentService` → `IdempotencyService`. The authenticated subject scopes the claim. The service fingerprints the validated intent and delegates ledger posting.
3. Open `LedgerService` and `WalletBalanceWriter`. Inspect the row locking order, guarded debit, and postings. Flyway migrations enforce constraints at commit.
4. Follow `TransactionHistoryService` and `AdminService`. Owner history is based on ledger-account involvement. Admin endpoints recheck the stored role.
5. Inspect `LedgerReconciliationService`. One SQL statement produces totals and the discrepancy page from the same snapshot.
6. Trace the [Compose and CI pipeline](CONTAINERS.md) from Nginx to Spring and PostgreSQL, then from tests and scans to publication. See the [architecture diagrams](ARCHITECTURE.md) for the complete flow.

## Interview questions and concise answers

| Question | Answer |
|---|---|
| Why PostgreSQL and a modular monolith? | One transactional database keeps the write path atomic. Feature packages retain clear boundaries. Splitting services would require explicit coordination around money movement. |
| Why retain a balance projection? | It makes ordinary wallet reads cheap. The ledger can reconstruct the balance independently so reconciliation can detect projection drift. |
| What if the sender debit succeeds and the recipient credit overflows? | PostgreSQL rolls back the transaction, including the debit, claim, receipt, and any posting writes. The API returns 422 for a balance limit violation. |
| What if two requests use the same key at once? | The unique constraint serializes competing claim inserts. The loser reads the committed receipt in another statement at READ COMMITTED. Changed intent gets 409. |
| What if the client disconnects after commit? | The response bytes are stored with the posting. A later matching request retrieves them even after the application restarts. |
| How do you prevent a double spend? | The ledger locks affected wallet rows in a consistent order, then applies a conditional debit within the same transaction. |
| Can deadlocks still occur? | Other lock holders may create cycles. The payment boundary retries selected PostgreSQL lock errors in fresh transactions, with bounded attempts and a 503 retry hint when exhausted. |
| Why does reversal append entries? | Swapping accounts records a real compensating event while preserving the original journal. A unique reference blocks two reversals of the same original. The reverse debit still requires sufficient funds. |
| How do you address JWT revocation and refresh replay? | Access JWTs expire quickly. Refresh rotation serializes on the family, and reuse revokes it. Logout revokes the family. Admin requests additionally verify the current database role. |
| Why is an HttpOnly cookie insufficient by itself? | It limits JavaScript access but browsers attach cookies automatically. SameSite, a required custom header, and an exact Origin policy protect cookie-using session requests. |
| What is the main testing challenge? | Real concurrency and PostgreSQL semantics matter. Testcontainers covers database behavior, Chromium covers session and payment interactions, and the Python recovery harness coordinates failures and independently audits SQL invariants. |
| What do the benchmark numbers mean? | They describe short timed bursts at specific worker counts. Contention and machine conditions change results. A same-key replay rate measures a different path from fresh writes. |
| How are the shipped images related to tests? | CI runs browser tests and scans against built images, checks archived checksums before publishing, and verifies the registry manifest's config digest against the tested archive. |

## What I would improve at larger scale

Measure sustained load and inspect lock waits, pool saturation, and hot-wallet skew before changing the write path. Consider cursor pagination, an evidence-based idempotency retention policy, restore drills, and migration/runtime database credentials. Coordinate rate limits across replicas and preserve trustworthy client identity at a controlled proxy. Use an outbox only when a durable integration is needed. Cloud TLS and private monitoring need deployment-specific verification. The current project uses simulated INR, fixed-pair postings, full reversals, and local benchmarks.
