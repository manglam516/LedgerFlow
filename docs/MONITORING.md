# Monitoring and audit logs

The optional Compose file contains Prometheus and Grafana. It neither starts PostgreSQL nor runs LedgerFlow. Both console ports bind to loopback. Prometheus scrapes the application's restricted Actuator endpoint with its own bearer credential. Grafana provisions a datasource and a nine-panel dashboard from the files in `monitoring/`. HTTP scrape access is intended for local development. Production networking and TLS are covered by Step 16.

## Start and stop

1. Build the backend with `./mvnw clean verify`. For a fully disposable run, use the smoke command below. For manual use, run the application as described in the security guide and make its listener reachable from the monitoring containers. The default Prometheus target is `host.docker.internal:8080`. On Linux the host gateway normally cannot reach a loopback-only app listener. Supply a reachable private target through a copy of `monitoring/prometheus.yml` selected by `PROMETHEUS_CONFIG`.
2. Generate separate strong random values for `METRICS_TOKEN` and the Grafana admin password. Store them in separate files outside the repository. Export their absolute paths as `METRICS_TOKEN_FILE` and `GRAFANA_PASSWORD_FILE`. Start LedgerFlow with the same `METRICS_TOKEN` as the token file. The container users need read access to the mounted files. For local use, a private directory with mode 0700 and files with mode 0444 works without exposing the files through the host directory.
3. Run the commands below from the repository root. Sign in to Grafana as `admin` with the password from its file and open **LedgerFlow overview**. `PROMETHEUS_PORT` and `GRAFANA_PORT` override the local ports, which default to 9090 and 3000. Use the same configuration variables for shutdown.

```sh
docker compose -p ledgerflow-monitoring -f monitoring/compose.yaml up -d
docker compose -p ledgerflow-monitoring -f monitoring/compose.yaml down
```

Automated verification pulls the monitoring images, starts a separate Compose project, creates a disposable PostgreSQL database, and uses local Chrome. It checks actual Prometheus samples and the Grafana datasource proxy, renders the dashboard with Chromium, then removes its own containers and temporary credentials. The screenshot and logs are written under `target/`.

```sh
./mvnw clean verify
npm --prefix frontend ci
python3 -B scripts/verify_monitoring.py
```

## Metrics

| Series | Meaning |
|---|---|
| `up{job="ledgerflow"}` | Prometheus established an authorized scrape. |
| `http_server_requests_seconds_*` | HTTP requests and duration, grouped by method, route template and outcome. |
| `jvm_memory_used_bytes` | JVM memory in bytes, grouped by area and memory pool. |
| `hikaricp_connections_active` | Active connections by configured Hikari pool. |
| `ledgerflow_payment_committed_total` | New postings, incremented only after the database transaction commits. Type is top-up, transfer, or reversal. Replays do not increment it. |
| `ledgerflow_idempotency_requests_total` | Replays and conflicts, labeled by outcome. |
| `ledgerflow_reconciliation_discrepancies_{count,sum,max}` | Completed reconciliation reads and their discrepancy counts. The sum accumulates observations, including repeated observations of the same discrepancy. |
| `ledgerflow_security_rate_limited_total` | Throttled requests by configured scope. |
| `ledgerflow_auth_expired_families_removed_total` | Expired refresh families removed by the cleanup job. |

A fresh process can have no series for an event that has never occurred. The metrics are operational signals. PostgreSQL remains the authoritative record of payments and balances. No custom metric uses an actor ID, wallet ID, transaction ID, request ID, IP, email, token, or payment key as a label.

## Structured and audit logging

Spring Boot emits ECS JSON. LedgerFlow generates an `X-Request-Id` for each servlet request, ignores client-supplied values, and adds `request_id` to application logs written during that request. Scheduled jobs have no incoming request to correlate. Audit events record registration, login, refresh, logout, administrative reads and reversals, and other 401 or 403 decisions. Each records a fixed action and HTTP status. Authenticated decisions can include the signed actor UUID. Audit events omit request bodies, query strings, raw URLs, credentials, cookies, and idempotency keys. Treat actor identifiers as restricted log data. Scheduled reconciliation logs only summary counts. Authorized admins can inspect discrepancies through the API.

Logs are process output and require an external collector, access control, retention, and storage with tamper protection for production use. This step does not add audit storage to the ledger transaction. The independent SQL audit verifies committed financial state separately.

## Dependency checks

Run the checks from the repository root. A nonzero advisory result requires review. An API error means the scan is incomplete.

```sh
mkdir -p target
./mvnw org.apache.maven.plugins:maven-dependency-plugin:3.10.0:list -DoutputFile=target/security-maven-dependencies.txt
python3 scripts/audit_maven.py target/security-maven-dependencies.txt target/security-maven-osv.json
npm --prefix frontend audit --json > target/security-npm-audit.json
```

The Maven check sends resolved package coordinates and versions to the OSV public advisory API. It includes test scope, and excludes build-plugin dependencies, the JDK, the OS, and container layers. The npm check uses the lockfile and the npm advisory registry, including dev dependencies. Zero matches describes the sources and versions checked at scan time. Image and OS verification remain deployment work.
