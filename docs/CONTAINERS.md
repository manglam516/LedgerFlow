# Containers and CI/CD

LedgerFlow has a Spring Boot image and a static React image. Both run as non-root users. The Java 21 build stage uses the Maven Wrapper with a build cache. The runtime stage contains the Java 21 JRE and the executable JAR. The Node 24 build stage installs the locked npm tree, type-checks and builds Vite. The runtime stage uses unprivileged Nginx and contains the compiled assets. Build contexts exclude local environment files, private key formats, dependencies, reports and unrelated project files. The image bases and Trivy scanner use digest pins. Review and update those pins when security patches ship. The runtime stages also enforce minimum patched Alpine package versions for the findings recorded in Step 15.

## Startup options

The host development workflow stays the same. `docker compose up -d` uses `compose.yaml` and its existing PostgreSQL volume and loopback port. Spring Boot and Vite run on the host. See the [session workflow](SESSION_WORKFLOW.md).

The separate stack uses its own named PostgreSQL volume. From the repository root, copy `.env.stack.example` to `.env.stack`, then fill in the database password and a different generated JWT signing key. Keep the file local.

```sh
cp .env.stack.example .env.stack
docker compose --env-file .env.stack -f compose.stack.yaml build
docker compose --env-file .env.stack -f compose.stack.yaml up -d --wait
```

Open `http://127.0.0.1:8088`. If the port changes, update both `FRONTEND_PORT` and `LEDGERFLOW_BROWSER_ORIGIN`. Stop with the following command. A later start uses the same stack data.

```sh
docker compose --env-file .env.stack -f compose.stack.yaml down
```

`BACKEND_IMAGE` and `FRONTEND_IMAGE` optionally select existing images. Set them to tested GHCR references, pull the two images with `docker compose --env-file .env.stack -f compose.stack.yaml pull backend frontend`, then start with `up -d --no-build --wait`. Image references pinned by manifest digest make rollback unambiguous.

## Networking and runtime settings

| Service | Network and exposed port |
|---|---|
| Nginx | Joins the edge and private app networks. Publishes a loopback port and forwards same-origin `/api/` traffic to `backend:8080`. |
| Spring Boot | Joins the private app and database networks. Publishes no host port. |
| PostgreSQL | Joins the private database network only. Publishes no host port. |
| Optional Prometheus | Joins the app and monitoring networks. Publishes no host port in the containerized stack. |
| Optional Grafana | Joins the monitoring and edge networks. Its console binds to loopback and requires credentials. |

Nginx serves SPA routes through `index.html` and serves fingerprinted assets with cache headers. It preserves the browser Origin, authorization header, refresh cookie and payment body. It drops untrusted forwarding headers, blocks Actuator paths, and sends the frontend CSP and frame protection. Auth traffic shares the browser origin. Backend authorization, cookie flags, CSRF protection, exact integer paise and idempotency remain controlled by the application.

PostgreSQL readiness gates backend startup. Backend readiness checks include database connectivity. Nginx starts after backend readiness and has its own local health probe. The app containers drop capabilities, use read-only root filesystems and have temporary writable directories. Spring gets 20 seconds per graceful shutdown phase, and Compose allows 30 seconds before forcing a stop. Configure CPU and memory limits with `{FRONTEND,BACKEND,POSTGRES}_CPUS` and `{FRONTEND,BACKEND,POSTGRES}_MEMORY`. The runtime image defaults to a heap limit proportional to container memory. `JAVA_TOOL_OPTIONS` and `LEDGERFLOW_HEALTH_URL` are overridable when running the image directly.

The stack requires `DB_NAME`, `DB_USER`, `DB_PASSWORD` and `JWT_SECRET` at runtime. Optional values include `JWT_TTL`, `REFRESH_TTL`, `REFRESH_COOKIE_SECURE`, `DB_POOL_MAX`, `DB_POOL_MIN` and `DB_CONNECTION_TIMEOUT_MS`. Credentials provided as environment variables can be read by Docker administrators. Keep them out of image layers and give frontend builds no backend credentials.

The local stack intentionally uses the development profile and private HTTP. The same images can be deployed with external configuration. A production topology must meet the existing `prod` checks for HTTPS, Secure cookies, a TLS-enabled or loopback backend listener, and PostgreSQL certificate verification. Configure a trusted public TLS edge and the Nginx upstream for that topology. Certificate provisioning, production wiring, and cloud rollout are Step 16. See the [security guide](SECURITY.md).

## Optional monitoring

Provide the absolute paths to the scrape token and Grafana password as `METRICS_TOKEN_FILE` and `GRAFANA_PASSWORD_FILE`. The backend reads the scrape token through Spring's config tree. Prometheus reads the same file over the mounted-secret path and accesses the backend by private DNS. Keep both files in a private directory with read access for the container service users.

```sh
docker compose --env-file .env.stack -f compose.stack.yaml -f monitoring/compose.stack.yaml up -d --wait
docker compose --env-file .env.stack -f compose.stack.yaml -f monitoring/compose.stack.yaml down
```

Grafana listens at `http://127.0.0.1:3000` by default. `GRAFANA_PORT` overrides the port. Use `{PROMETHEUS,GRAFANA}_MEMORY` and `{PROMETHEUS,GRAFANA}_CPUS` to tune local limits. The standalone monitoring Compose commands for host-run Spring Boot remain available. See the [monitoring guide](MONITORING.md).

## Continuous integration and delivery

The GitHub Actions workflow runs on pull requests and pushes to `main`. It verifies Java 21 with the Maven Wrapper and Testcontainers, runs npm tests, TypeScript, ESLint and the Vite build, and checks dependencies using OSV and npm audit. It builds both runtime images and runs the existing Chromium suite against those exact images through Nginx. The isolated database fixture uses tmpfs instead of a named volume. Java and npm cache dependencies. The Docker build steps also cache downloaded dependencies across builds that share a builder.

Trivy scans the saved runtime images and uploads JSON reports. Known fixable high and critical image findings fail the image gate. Unfixed findings remain visible in the report. Scanner failures fail the job. The npm gate fails on high or critical advisories, and the Maven OSV check fails on any match. This policy does not replace regular updates or a review of operating system, PostgreSQL and monitoring infrastructure.

Continuous delivery is the separate publishing job. It has no source checkout. It verifies the tested archive checksums before loading the images. After each push, it compares the registry manifest’s config digest to the hash of the config stored in the tested archive and records the manifest digest in the job summary. It runs only on successful pushes to `main`, and only that job receives package-write permission. Actions are pinned to full commit SHAs. The published names are `ghcr.io/<owner>/<repository>-backend:sha-<commit>` and `ghcr.io/<owner>/<repository>-frontend:sha-<commit>` for the Linux AMD64 runner. A commit tag identifies the build. Pin its digest to prevent later tag movement. Cloud deployment and production rollout remain manual and outside this workflow.

## Local verification

Build both images first. Install the frontend dependencies and Chromium with `npm --prefix frontend ci` and `(cd frontend && npx playwright install chromium)`. Then run the disposable check.

```sh
python3 -B scripts/verify_containers.py
```

Pass `--browser-channel chrome` to use installed Chrome and `--monitoring` to check the optional private scrape and Grafana provisioning. Pass `--persistent-db` to use a private temporary host directory as the disposable PostgreSQL data store and verify that the receipt survives replacing the database container. On macOS, set `TMPDIR=/private/tmp` for the persistence check if Docker Desktop cannot use the default temporary directory as a PostgreSQL bind mount. The script uses only disposable data. It starts a unique Compose project, verifies the proxied flows, tests graceful restart and byte-for-byte payment replay, runs an independent SQL audit, and cleans up its own containers. The workflow contains the image scan commands. It scans the Linux AMD64 runtime images on GitHub. Local Docker builds use the host architecture by default. See the [progress log](PROGRESS.md) for the measured local results.
