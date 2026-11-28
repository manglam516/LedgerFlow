# LedgerFlow frontend

LedgerFlow uses simulated INR funds. Start the Spring Boot backend and PostgreSQL using the repository's [local setup notes](../docs/PROGRESS.md#local-shutdownresume), then start Vite from this directory:

```sh
npm ci
npm run dev
```

Open the local URL printed by Vite. The proxy forwards `/api` to `http://127.0.0.1:8080` by default. If the backend listens elsewhere, copy `.env.example` to `.env.local` and set `LEDGERFLOW_API_TARGET`. This setting is read by the Vite process. Database credentials and the JWT signing key belong in the backend environment. Admin screens require an account provisioned as ADMIN on the backend. Public registration creates a USER account.

Set `LEDGERFLOW_BROWSER_ORIGIN` in the backend environment to the exact browser origin, including the port. For local HTTP on a loopback hostname, set `REFRESH_COOKIE_SECURE=false`. On HTTPS, use the default secure cookie setting. Session coordination requires a browser with Web Locks and local storage enabled. Local storage holds a session-change marker without credentials or user data.

```sh
npm run typecheck
npm run lint
npm test
npm run build
npm run preview
```

`preview` serves the local build and uses the same API proxy. Use Node.js 22.13+ on the 22.x line or Node.js 24+.

### Browser verification

The browser suite registers real accounts and posts simulated payments. It provisions one admin, briefly introduces a reconciliation discrepancy, and measures history query counts using `pg_stat_statements`. Run it with an empty disposable database reserved for the suite.

From the repository root, start PostgreSQL and Spring Boot:

```sh
docker run -d --rm --name ledgerflow-step12-verify-db \
  -e POSTGRES_USER=ledgerflow_qa -e POSTGRES_DB=ledgerflow_browser \
  -e POSTGRES_HOST_AUTH_METHOD=trust -p 127.0.0.1:55432:5432 postgres:17 \
  -c shared_preload_libraries=pg_stat_statements
docker exec ledgerflow-step12-verify-db psql -U ledgerflow_qa -d ledgerflow_browser \
  -v ON_ERROR_STOP=1 -c 'CREATE EXTENSION pg_stat_statements'
DB_NAME=ledgerflow_browser DB_USER=ledgerflow_qa DB_PASSWORD=unused \
  JWT_SECRET="$(openssl rand -base64 32)" JWT_TTL=PT20S \
  REFRESH_COOKIE_SECURE=false LEDGERFLOW_BROWSER_ORIGIN=http://127.0.0.1:15173 \
  SPRING_DATASOURCE_URL=jdbc:postgresql://127.0.0.1:55432/ledgerflow_browser \
  SERVER_ADDRESS=127.0.0.1 SERVER_PORT=18080 ./mvnw spring-boot:run
```

From `frontend/` in another terminal, run:

```sh
npm ci
npm run build
npx playwright install chromium
npm run test:e2e
```

Set `LEDGERFLOW_E2E_BROWSER_CHANNEL=chrome` when using an installed Google Chrome browser. To verify Secure cookie mode, run Spring with `REFRESH_COOKIE_SECURE=true` and set `LEDGERFLOW_E2E_COOKIE_SECURE=true` for Playwright. The final suite passed 10 Chromium scenarios in that mode on loopback. Playwright starts the built frontend on port 15173. Stop Spring and run `docker stop ledgerflow-step12-verify-db` after verification.

## Design decisions

| Choice | Why and trade-off |
| --- | --- |
| React and TypeScript | Share forms, tables, dialogs, and loading states across wallet and admin screens. Types describe the Spring DTOs at compile time. Vanilla HTML, CSS, and JavaScript would remove framework and build overhead, with more manual DOM and state synchronization as the application grows. |
| Vite and Tailwind CSS | Vite builds modules and proxies API traffic during local development. Tailwind provides shared design tokens and responsive styling. Plain CSS alone would reduce tooling and require maintaining more styling conventions manually. |
| React Router and Context | Nested routes share the authenticated shell and admin guard. Context holds the active session, with server-side authorization enforced on each API call. A separate state library would add overhead for the small amount of shared state. |
| Axios and lossless JSON | One client applies auth headers, timeouts, cancellation, and exact JSON handling. Native fetch could do the same with a custom wrapper. Integer paise stay as `BigInt` in memory and JSON integers on the wire. Recharts plots counts and the adjacent table displays exact monetary totals. |
| In-memory access JWT and HttpOnly refresh cookie | Bearer JWTs authorize API calls for up to 15 minutes. The cookie restores a session after reload and rotates when a protected call encounters an expired access token. Browser storage holds neither credential. A successful logout revokes the refresh family. Previously issued access tokens can remain valid until expiry. |
| Idempotent payment confirmation | A synchronously acquired client lock blocks duplicate clicks, and tab-scoped session storage keeps an unresolved request and its key across reloads and sign-in. Replays send the same operation and payload. Closing the tab or clearing browser storage loses the saved retry information. The backend owns posting and replay guarantees. |
