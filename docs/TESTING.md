# LedgerFlow testing

Run these commands from the repository root with Java 21 or newer, Docker, Python 3.9 or newer, and the Node version required by the frontend package. Start Docker Desktop if needed. The development Compose service can be stopped or running. The verification commands provision their own PostgreSQL 17 databases.

```sh
./mvnw clean verify
npm --prefix frontend ci
npm --prefix frontend run typecheck
npm --prefix frontend run lint
npm --prefix frontend run build
npm --prefix frontend run test:coverage
(cd frontend && npx playwright install chromium)
python3 scripts/verify_reliability.py browser
python3 scripts/verify_reliability.py recovery
python3 scripts/verify_reliability.py load
python3 scripts/verify_reliability.py load --workers 16 --rounds 3
for run in 1 2 3; do
  python3 scripts/verify_reliability.py recovery || exit 1
done
```

Use the browser option `--browser-channel chrome` to run an installed Chrome. The three harness modes require the executable JAR produced by Maven verification. When rerunning only the harness, rebuild it with `./mvnw -DskipTests package` after changes to the backend. Testcontainers and the harness require permission to use the Docker socket. First-time setup may access Maven Central, npm, Docker Hub and the Playwright browser CDN.

## Isolation and fixtures

Testcontainers shares one PostgreSQL 17 container for the lifetime of the backend test JVM. Spring's dynamic test properties route the application and Flyway to that container. Test transactions roll back in most cases. Tests that exercise commits manage their own fixtures and cleanup. This keeps Spring's test context cache usable while retaining PostgreSQL semantics for constraints and locks. An embedded database would start faster and would exercise different SQL and locking behavior.

Each live mode creates and owns a disposable PostgreSQL container, starts the real application with generated credentials and loopback ports, and cleans up its own resources. It uses deterministic user names, amounts, concurrency levels and keys. The harness takes no external database URL or API target. Browser tests use a labeled disposable container and real Vite proxy, Spring API, and PostgreSQL. Diagnostics are available in `target/reliability-app.log`. An uncatchable process termination can leave the disposable container running. Identify this harness's containers with `docker ps -a --filter label=com.ledgerflow.reliability=disposable`.

## What each run measures

- **Maven** covers validation, refresh, authorization, provisioning, payments, reversals, reconciliation and database constraints. JaCoCo writes HTML and XML under `target/site/jacoco/`. Use covered lines and branches to find untested business logic. SQL trigger behavior is covered by PostgreSQL assertions and falls outside JaCoCo's Java bytecode measurement.
- **Frontend** uses Node's native V8 coverage for modules loaded by the unit tests. The current report covers only `api.ts`, including serialization, exact money and error handling. Browser scenarios exercise route protection, refresh on payment expiry, and exact same-key replay after an interrupted response. Browser coverage includes Chromium only and has no UI line percentage.
- **Recovery** checks insufficient-funds rollback, a held wallet lock through retry exhaustion, same-key retry, a real PostgreSQL deadlock, PostgreSQL stop and restart while Spring remains up, and application restart. Receipts for the original and outage-recovered payments must match the stored response bytes after restart. The run also checks one winner in a concurrent admin reversal, exact replay, owner history, and reconciliation. The PostgreSQL outage starts before the tested request. A separate backend case verifies rollback after the debit when credit would overflow.
- **Load** uses Python's standard library and a synchronized start for each burst. The same six scenarios run at 2, 4, 8, and 16 workers with five rounds at each level. The scenarios cover concurrent top-ups, transfers, a shared recipient, competing debits, identical keys, and mixed reads and writes. Each phase checks exact expected balances and counts, paired entries, and reconciliation. Only the expected insufficient-funds response counts as a business rejection. Other invalid statuses and transport failures count as unexpected errors.

Use `python3 scripts/verify_reliability.py load --workers 2 4 --rounds 3` for a shorter run. Worker count caps at 32 and rounds at 20. Output includes worker and request counts, client-observed nearest-rank p50, p95 and p99, observed requests per second, measured burst duration, counts and rates for both rejection classes, and a post-workload resource snapshot. Throughput includes thread-pool setup for each burst and excludes fixture setup and SQL verification between phases. Small sample counts make tail percentiles noisy. The resource sample is a point-in-time observation. The load runner favors a reproducible local check and a small dependency footprint. k6 would support fixed arrival rates, connection reuse studies, and richer time-series reporting for a later sustained-load exercise.

## Independent database audit

At the end of each live run, the harness executes `scripts/audit_reliability.sql` through PostgreSQL's `psql` client in a read-only repeatable-read transaction. This recomputes ledger and wallet totals independently from the application and the workload's expected-balance checks. It counts missing or invalid receipts, partial postings, duplicate keys or reversals, unbalanced entries, negative wallets, and projection drift. It also verifies the exact list of successful Flyway versions. The concurrent same-key tests compare all successful responses with each other and check their bytes against the persisted receipt. Run the audit only in the disposable stack created by the harness.

The final test counts, coverage, load samples and recovery results are in the [progress log](PROGRESS.md#step-13--comprehensive-testing-and-reliability-verification--30-november-2026). The final pass covers fresh initialization. Step 12 contains the populated V7 upgrade result. The current checks use Chromium on loopback and exercise a database outage that starts before the test request. Other browser engines, live HTTPS, an outage during the commit itself, and sustained production capacity remain unverified.
