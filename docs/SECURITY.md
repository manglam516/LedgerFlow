# Security and observability

LedgerFlow serves the browser API with short-lived HS256 access tokens and opaque refresh cookies. The API validates the signing algorithm, issuer, canonical UUID subject, role, issued-at time, expiry, and a maximum token lifetime of 15 minutes. The decoder sends a generic Bearer challenge on authentication failures. Keep signing keys out of logs and source control. Rotating the single signing key invalidates existing access tokens. A valid refresh family can issue a new access token after rotation.

Refresh cookies are host-only, HttpOnly, SameSite=Strict, and scoped to the auth API. Production requires Secure cookies. Session-changing browser routes retain exact-origin CORS and the custom session header. Bearer-only payment routes receive credentials through the Authorization header. Refresh rotation and family revocation are atomic. Expired-family cleanup runs in production every five minutes and removes up to 1,000 families per run. It keeps all reuse evidence until the absolute expiration and skips rows locked by concurrent rotations. An access token already issued during logout remains usable until expiry. Sensitive admin operations still verify the current database role.

BCrypt uses cost 10 by default and cost 12 in production. Configure `BCRYPT_STRENGTH` between 10 and 14 and measure the effect before raising it. Existing hashes retain their original cost, and BCrypt still rejects passwords over 72 UTF-8 bytes. The existing registration policy, duplicate-registration response, account-scoped history, parameterized SQL, exact integer paise and immutable ledger rules remain in force. Production suppresses Hibernate SQL output and SQL error details. The API omits exception messages and binding details from its fallback error responses.

## Request limits

Each process uses a fixed window starting at the first request in a bucket. The default window is one minute. Anonymous login, registration and refresh limits use the socket peer address. Payments and reversals share a budget per JWT subject. On-demand admin reconciliation has a separate budget per subject because the database scans wallet and ledger data. On exhaustion the API returns 429 with `Retry-After` in seconds. The filter runs before the controller and creates no idempotency claim. A caller must keep the same payment key and body when retrying, including after an earlier response was lost. The frontend retains its pending attempt after a 429.

Production defaults are 25 login, 10 registration, 60 refresh, 120 payment, and 60 reconciliation requests per window. The matching variables are `RATE_LOGIN`, `RATE_REGISTER`, `RATE_REFRESH`, `RATE_PAYMENT`, and `RATE_ADMIN`. Set `RATE_WINDOW` as an ISO-8601 duration. `RATE_BUCKETS_PER_SCOPE` bounds each map at 4,096 keys by default. When full, a scope rejects new keys until an entry expires, and existing keys keep their budgets. The limiter uses only the socket peer address and ignores forwarded IP headers. Users behind the same NAT or reverse proxy share an anonymous budget. A production proxy should enforce its own client-aware limits using addresses from a trusted network boundary. Multiple app instances maintain independent budgets, and a restart resets the local state.

The servlet caps request headers at 8 KiB. Auth and payment writes have an 8 KiB body cap by default, enforced even for bodies without a declared length. Set `MAX_REQUEST_BODY_BYTES` from 1,024 to 65,536. Multipart requests are disabled. The TLS edge should also enforce header and body limits and a body read deadline.

## Profiles and HTTPS

Use `SPRING_PROFILES_ACTIVE=dev` for local HTTP with an exact loopback origin and local-only credentials. The default profile retains Secure cookies unless explicitly overridden. Use `SPRING_PROFILES_ACTIVE=prod` for production. Required production settings include:

- `JWT_SECRET` containing a randomly generated Base64 key of at least 32 decoded bytes.
- `LEDGERFLOW_BROWSER_ORIGIN` containing the exact public HTTPS origin. `REFRESH_COOKIE_SECURE` must stay enabled.
- `DB_URL` containing a PostgreSQL JDBC URL with exactly one `sslmode=verify-full` parameter. Keep `DB_USER` and `DB_PASSWORD` separate. Configure the PostgreSQL CA through `sslrootcert` or the driver's supported trust configuration.
- `APP_BIND_ADDRESS` set to loopback for a same-host HTTPS proxy, or a listener with Spring Boot native TLS enabled. Forwarded headers stay disabled. The loopback app port should remain internal. For native TLS, configure the certificate through Spring Boot's external SSL settings.

`DB_POOL_MAX`, `DB_POOL_MIN` and `DB_CONNECTION_TIMEOUT_MS` control Hikari. PostgreSQL JDBC options `connectTimeout` and `socketTimeout` can bound driver waits. Flyway and Hibernate validation are required in production.

The API sets a restrictive CSP, frame denial and MIME-sniffing protection. It sends HSTS on secure requests. A TLS-terminating proxy must add HSTS at the public HTTPS boundary. Apply the Vite preview policy to production HTML at the static host, including frame denial and same-origin script and API connections. The policy allows inline style attributes for chart layout. The Vite preview sends these headers for local production-build verification. Browser JS contains no database, JWT, or monitoring credentials. Route the same-origin `/api` path to the backend. Keep `/actuator` off the public frontend route. React renders user-supplied strings as text.

## Monitoring

`GET /actuator/health/liveness` and `GET /actuator/health/readiness` expose only aggregate status. Readiness includes PostgreSQL connectivity. Protect the actuator surface at the network edge. `GET /actuator/prometheus` additionally requires a dedicated randomly generated bearer credential from `METRICS_TOKEN`. An empty setting denies all scrape requests. Configure Prometheus with a secret-mounted authorization credentials file and scrape over a private or TLS-secured route. The token grants no wallet or administrator access. All other actuator web paths are denied.

The registry exports JVM, process, connection-pool, and HTTP metrics, plus counters for throttled scopes and removed refresh families and a summary of scheduled and on-demand reconciliation discrepancies. Custom metrics use only fixed labels and contain no user identifiers, addresses, payment keys, or token values. The optional monitoring stack includes a provisioned dashboard. Deployment alerting remains outside this step.

Run `./mvnw clean verify` for the Testcontainers regression suite. Use the [testing guide](TESTING.md) for the isolated browser and recovery runs. Certificate provisioning, TLS proxy setup, and cross-instance rate enforcement require deployment verification.

## Threat model and audit scope

LedgerFlow assumes untrusted browser input and a trusted database and deployment boundary. Account-spoofing and cross-user reads are constrained by JWT identity and service-level ownership. Cookie auth routes require an exact Origin when present and the session header. A script running on the trusted browser origin can still act with the user's session. Session and payment rate limits reduce local abuse, while volumetric abuse and proxy-level client identification require edge controls. A privileged database or host operator remains inside the trust boundary. Monitoring uses a separate bearer credential so a scrape credential grants no wallet or administrator access.

The [monitoring guide](MONITORING.md) describes the optional stack, audit events, correlation IDs, metrics and dependency scans. Live certificate provisioning, deployment-edge headers and private scrape networking are deferred to Step 16.
