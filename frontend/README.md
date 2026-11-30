# LedgerFlow frontend

LedgerFlow uses simulated INR funds. Start the Spring Boot backend and PostgreSQL using the repository's [local setup notes](../docs/SESSION_WORKFLOW.md#2-start-the-development-environment), then start Vite from this directory:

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

The browser suite uses real Spring APIs and its own disposable PostgreSQL 17 database.
Install frontend dependencies and a Chromium browser, then run the harness from the repository root.

```sh
npm --prefix frontend ci
(cd frontend && npx playwright install chromium)
./mvnw -DskipTests package
python3 scripts/verify_reliability.py browser
```

If Google Chrome is already installed, use
`python3 scripts/verify_reliability.py browser --browser-channel chrome`.
The harness starts Spring Boot on a loopback port with a short JWT lifetime and Secure cookies. Playwright starts the built frontend on a separate loopback port. The harness creates a new database with `pg_stat_statements` for the existing query-count checks and cleans up after the run.

Run `npm run test:coverage` from `frontend/` for coverage of modules exercised by the Node tests. Playwright covers real browser flows separately. See the [testing guide](../docs/TESTING.md) for the full verification commands.

## Design decisions

| Choice | Why and trade-off |
| --- | --- |
| React and TypeScript | Share forms, tables, dialogs, and loading states across wallet and admin screens. Types describe the Spring DTOs at compile time. Vanilla HTML, CSS, and JavaScript would remove framework and build overhead, with more manual DOM and state synchronization as the application grows. |
| Vite and Tailwind CSS | Vite builds modules and proxies API traffic during local development. Tailwind provides shared design tokens and responsive styling. Plain CSS alone would reduce tooling and require maintaining more styling conventions manually. |
| React Router and Context | Nested routes share the authenticated shell and admin guard. Context holds the active session, with server-side authorization enforced on each API call. A separate state library would add overhead for the small amount of shared state. |
| Axios and lossless JSON | One client applies auth headers, timeouts, cancellation, and exact JSON handling. Native fetch could do the same with a custom wrapper. Integer paise stay as `BigInt` in memory and JSON integers on the wire. Recharts plots counts and the adjacent table displays exact monetary totals. |
| In-memory access JWT and HttpOnly refresh cookie | Bearer JWTs authorize API calls for up to 15 minutes. The cookie restores a session after reload and rotates when a protected call encounters an expired access token. Browser storage holds neither credential. A successful logout revokes the refresh family. Previously issued access tokens can remain valid until expiry. |
| Idempotent payment confirmation | A synchronously acquired client lock blocks duplicate clicks, and tab-scoped session storage keeps an unresolved request and its key across reloads and sign-in. Replays send the same operation and payload. Closing the tab or clearing browser storage loses the saved retry information. The backend owns posting and replay guarantees. |
