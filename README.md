# LedgerFlow

LedgerFlow is a locally runnable digital wallet and payments ledger for simulated INR. It demonstrates how to keep money movement consistent when requests race, clients retry, or a response is lost after the database commits. It includes a user wallet, an operations console, and a containerized verification pipeline. Public cloud deployment and live production TLS verification are deferred.

## What it does

- Registers users and provisions one wallet and accounting account per user.
- Supports simulated top-ups, wallet-to-wallet transfers, and searchable transaction history.
- Lets administrators inspect activity, post full reversals, and reconcile balances against the ledger.
- Restores browser sessions with rotating refresh cookies and preserves unresolved payment retries across reloads in the same tab.
- Exposes optional private Prometheus metrics and a provisioned Grafana dashboard.

## Architecture

```mermaid
flowchart LR
    Browser["Browser · React + TypeScript"] --> Edge["Nginx · SPA and same-origin API"]
    Edge --> API["Spring Boot · Java 21 modular monolith"]
    API --> DB["PostgreSQL 17 · Flyway V1–V8"]
    Prometheus["Optional Prometheus"] -->|"Authenticated scrape"| API
    Grafana["Optional Grafana"] --> Prometheus
```

| Area | Stack |
|---|---|
| Frontend | React, TypeScript, Vite, Tailwind CSS, Axios, React Router, Recharts, lossless JSON |
| Backend and data | Java 21, Spring Boot, Spring MVC, Spring Security, Spring Data JPA/Hibernate, JDBC, HikariCP, PostgreSQL 17, Flyway |
| Verification | Maven Wrapper, JUnit, Testcontainers, JaCoCo, Node test runner, Playwright Chromium, Python, OSV, npm audit, Trivy |
| Runtime and delivery | Docker Compose, Nginx, Actuator, Micrometer, Prometheus, Grafana, GitHub Actions, GHCR |

**Accounting.** A ₹100.50 top-up posts 10,050 paise as a debit to simulated clearing and a credit to the user's wallet liability. A transfer debits the sender and credits the recipient. PostgreSQL checks the posting pair at commit. Wallet balances are a read projection, and reconciliation compares them against ledger credits minus debits. Reversals append opposite entries linked to the original.

**Retries and concurrent writes.** A database uniqueness constraint scopes an idempotency key to a user across payment operations. Matching retries replay the original successful status and body. A different request with the same key receives 409. The claim, wallet updates, posting, and receipt share one transaction. Ordered row locks serialize updates to overlapping wallets, and a guarded debit prevents overspending. Use a new key for a new payment intent.

**Security.** Spring Security validates short-lived HS256 access JWTs. Axios keeps the access token in memory. Rotating opaque refresh tokens use an HttpOnly, SameSite=Strict cookie and hashed database records. Session requests require a custom header and are checked against the configured browser origin. The API scopes reads to the authenticated user and rechecks the current database role for administrative operations.

## Screenshots

| Wallet overview | Admin analytics |
|---|---|
| ![Wallet overview with a simulated INR balance and recent transactions](docs/images/wallet.jpg) | ![Admin overview showing wallet and payment totals](docs/images/admin.jpg) |

[Sign in](docs/images/sign-in.jpg) · [Top-up](docs/images/top-up.jpg) · [Transfer](docs/images/transfer.jpg) · [History](docs/images/history.jpg) · [Transaction details](docs/images/transaction.jpg) · [Reconciliation](docs/images/reconciliation.jpg) · [Mobile](docs/images/mobile.jpg) · [Grafana](docs/images/grafana.jpg)

## Run locally

Install Git and Docker with Compose v2. From the project root, copy the stack environment template, set a local database password, and generate a separate signing key with `openssl rand -base64 32`.

```sh
cp .env.stack.example .env.stack
# Fill in DB_PASSWORD and JWT_SECRET in .env.stack before continuing.
docker compose --env-file .env.stack -f compose.stack.yaml up -d --build --wait
```

Open **http://127.0.0.1:8088** and register. To try a transfer, create a second dummy user and copy their full wallet ID. The [container guide](docs/CONTAINERS.md) covers configuration, monitoring, and prebuilt images.

```sh
docker compose --env-file .env.stack -f compose.stack.yaml down
```

The database volume remains available for the next startup. For host development, use Java 21 and Node.js 24. Copy `.env.example` to `.env` and fill in local values. Set `LEDGERFLOW_BROWSER_ORIGIN=http://localhost:5173` and `REFRESH_COOKIE_SECURE=false` for local HTTP.

```sh
docker compose up -d
set -a
. ./.env
set +a
./mvnw spring-boot:run
```

In another terminal, run `npm --prefix frontend ci` and `npm --prefix frontend run dev`. The [session workflow](docs/SESSION_WORKFLOW.md) covers local shutdown.

## Verification and delivery

The local release verification is recorded in the [progress log](docs/PROGRESS.md#step-17--final-documentation-and-repository-polish--30-november-2026). The earlier [verified Step 15 GitHub Actions run](https://github.com/manglam516/LedgerFlow/actions/runs/46440773837) passed 82 Java tests, 9 Node tests, and 10 Chromium scenarios through Nginx. ESLint, TypeScript, production builds, Maven and npm advisory checks, and Trivy image scans also passed for that run. The local recovery suite exercised deadlocks, database interruption, concurrent reversals, and exact receipt replay after restart. Independent SQL audits checked wallet balances, balanced postings, and idempotency claims.

The Step 14 bounded benchmark sent 900 requests at up to 16 workers, with 75 expected insufficient-funds rejections and zero unexpected failures. At 16 workers, transfers measured **429.6 requests/s** and **39.9 ms p99**. The shared-recipient workload reached **298.7 requests/s** and **58.8 ms p99**. These were short local bursts with different contention patterns. See the [benchmark tables and methodology](docs/PROGRESS.md#step-14-final-verification) for context.

On a successful push to `main`, a separate job publishes the verified Linux AMD64 image archives to GHCR. The [publish job summary](https://github.com/manglam516/LedgerFlow/actions/runs/46440773837) records digest verification. The verified Step 15 application images use tag `sha-95e9e1362300617c048358f28a9b8cd7c6219218`:

- `ghcr.io/manglam516/ledgerflow-backend@sha256:41159cbe321ce8ccab43eb0ba5c1a743a1758a3db3c3db3750d4f93450923074`
- `ghcr.io/manglam516/ledgerflow-frontend@sha256:b85759cf985a2c099b76b9ee7eeba76159ea1a698ed8e818dcbedb9faef1d353`

Package access may require registry credentials. CI verifies pull requests without granting them package-write permission.

## Repository map

| Path | Contents |
|---|---|
| `src/main/java/com/ledgerflow/` | Feature packages and transactional services |
| `src/main/resources/db/migration/` | Flyway schema, ledger constraints, and session tables |
| `src/test/`, `frontend/test/`, `frontend/e2e/` | PostgreSQL integration, Node, and browser tests |
| `frontend/` | React application and Nginx build |
| `scripts/`, `monitoring/` | Verification harnesses, SQL audits, and monitoring configuration |
| `.github/workflows/` | Verification and image publishing |

Read the [architecture](docs/ARCHITECTURE.md), [API reference](docs/API.md), [security guide](docs/SECURITY.md), [monitoring guide](docs/MONITORING.md), [testing guide](docs/TESTING.md), and [interview guide](docs/INTERVIEW_GUIDE.md).

## Known limitations

Funds are simulated and restricted to INR. The ledger supports two-entry postings and full reversals. Rate limits are instance-local, idempotency receipts have no expiry, and large histories may benefit from cursor pagination. Reconciliation detects drift for investigation. Production TLS, managed backups and restore drills, private scrape networking at the deployment edge, and sustained-capacity testing remain future work.
