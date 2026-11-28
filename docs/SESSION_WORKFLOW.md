# LedgerFlow — Session Workflow

Reusable prompts and terminal commands for daily development with Codex in IntelliJ.

## 1. Start a Codex session

Paste this into a new Codex session:

```text
Read AGENTS.md, docs/PROJECT_CONTEXT.md and docs/PROGRESS.md. Inspect the existing codebase, summarize our current progress and explain the next milestone. Wait for my approval before implementing anything.
```

## 2. Start the development environment

Open Docker Desktop and run these commands from the LedgerFlow project root in the IntelliJ terminal. Ensure the local `.env` file contains the database credentials and JWT_SECRET. Generate a signing key with `openssl rand -base64 32` and save it as JWT_SECRET in that ignored file. JWT_TTL is optional and defaults to PT15M.

```bash
docker compose up -d

set -a
source ./.env
set +a

./mvnw spring-boot:run
```

- `docker compose up -d`: starts PostgreSQL in the background.
- `set -a` / `source ./.env` / `set +a`: loads and exports the local environment variables.
- `./mvnw spring-boot:run`: starts the Spring Boot backend.

Only start the services when needed for implementation or verification.

## 3. End a Codex session

Paste this into Codex before ending the session:

```text
Update docs/PROGRESS.md with today's accomplishments, files modified, design decisions, alternatives considered, verification results, pending issues and the exact next steps. Do not start any new implementation.
```

## 4. Stop the development environment

Stop Spring Boot with `Ctrl+C` in its running terminal, then run:

```bash
docker compose stop
```

You can now quit Docker Desktop. Avoid `docker compose down -v`, which deletes the database volume.
