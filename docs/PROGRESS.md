# LedgerFlow — progress log
Updated 28 November 2026. Estimated overall progress is 30%, a rough planning estimate based on completed backend setup, user persistence, authentication, and wallet provisioning.

## Current status
- Initial requirements and design are agreed. The backend uses Spring Boot 4.2.0, targets Java 21, and builds with Maven Wrapper 3.10.2. This session used Java 25.0.2 on macOS ARM64.
- The local PostgreSQL environment, Flyway V1, user entity, and user repository are implemented and verified. Both original reference PDFs are in the repository.
- Registration, login, the authenticated user profile, and wallet provisioning and reads are implemented. Payments, ledger, idempotency, frontend, CI, and deployment are pending.

## Pre-commit database configuration — 27 November 2026
- Changed `compose.yaml` and `src/main/resources/application.properties` to use `DB_NAME`, `DB_USER`, and `DB_PASSWORD`. Added a committable `.env.example` with a blank password and an ignored local `.env` with the existing development settings.
- One set of variables keeps the container and the host-run app aligned. Compose reads `.env` for substitution and requires nonempty values. For Spring Boot, export the variables before launching Maven or set them in the IntelliJ run configuration. The terminal workflow uses `set -a`, `source ./.env`, then `set +a` from the project root. Explicit export adds a launch step and keeps credential loading outside application code.
- `git check-ignore -v .env` confirmed the local file is ignored. `git ls-files --cached --others --exclude-standard -- .env .env.example` listed only `.env.example`. `docker compose config --quiet` passed, and a shell check confirmed all three variables were exported without displaying their values.
- The pre-commit scan found no match for the existing development password in Git-eligible files and no populated credential-like assignments in configuration or documentation, including the extracted text of both PDFs.
- Application startup, live database connectivity, and tests were outside this configuration check. The PostgreSQL volume was left intact.

## Git and GitHub setup — 27 November 2026
- Initial commit `f9bd861` set up the backend and local environment. Commit `65adc69` (`feat: add users schema and persistence layer`) added V1, the user module, its integration tests, and the progress log.
- Local `main` tracks `origin/main` at `git@github.com:manglam516/LedgerFlow.git`. After the push, `git ls-remote` confirmed GitHub's `main` and local `HEAD` both pointed to `65adc69ac901173edb96d95d52e92cb6906ce3c8`.
- Verified that Git ignores `.env`, `target/`, logs, and IntelliJ and VS Code settings. The first-commit review covered 17 eligible files, including `.env.example`, the Maven Wrapper, Java sources, shared configuration, Markdown, and text extracted from both PDFs. The existing development password was absent. The two credential-pattern matches were runtime variable references in Compose and the Maven Wrapper.

## PostgreSQL verification and users migration — 27 November 2026
- Added `src/main/resources/db/migration/V1__create_users_table.sql` after schema approval. Flyway owns schema changes through versioned SQL. Hibernate remains in validation mode.
- `users` has an application-supplied UUID primary key, a required display name that rejects empty and space-only values, a required canonical lowercase email of up to 254 characters with a unique constraint, and required text storage for the encoded password hash. Numeric identity keys would use smaller indexes. A case-insensitive index could retain email casing, while canonical storage makes equality checks straightforward and the unique constraint also covers concurrent inserts.
- The required text role defaults to `USER` and permits only `USER` and `ADMIN`. A PostgreSQL enum would add a separate type. Both required timestamps use `TIMESTAMPTZ` and default to `CURRENT_TIMESTAMP` on insert. Future write code will set `updated_at` on updates. A trigger could enforce that across multiple writers.
- `docker compose ps`, `pg_isready`, and an authenticated TCP `psql` query confirmed the local database was ready. Before migration, `public.flyway_schema_history` was the only application-schema table and contained zero rows.
- `./mvnw -o spring-boot:run` connected via Hikari to PostgreSQL 17.12, applied V1, and started successfully. A direct `psql` inspection with `\d public.users` confirmed all seven columns, their types and nullability, defaults, primary key, unique constraint, and three checks. The Flyway history query returned one successful row for version 1 and `V1__create_users_table.sql`.
- `./mvnw -o test` initially stopped before executing tests because the Surefire JUnit Platform provider (version 3.6.1) was missing from the local Maven cache. The retry with `./mvnw test` and Maven Central access passed. One Spring context test ran with zero failures, errors, or skips. Flyway validated V1 and confirmed the schema was up to date.

## User entity and repository — 27 November 2026
- Added `User`, `Role`, and `UserRepository` under `src/main/java/com/ledgerflow/user/`, with `src/test/java/com/ledgerflow/user/UserRepositoryTests.java` under the matching test package. Grouping by feature keeps the user module together inside the modular monolith.
- `User` maps to `public.users`. Hibernate assigns the UUID before insert, which lets Spring Data identify a new entity by its null ID. Constructor-assigned IDs would require explicit handling of new entity state. Role names are stored as text so enum order does not affect stored values. PostgreSQL supplies the insert timestamps, and Hibernate reads them back as `Instant`. This uses the same database clock as V1 and avoids duplicating timestamp defaults in Java.
- The repository exposes `findByEmail` and `existsByEmail` for canonical email values. The existence check gives callers an early answer. The database unique constraint guarantees that concurrent inserts cannot create duplicate emails.
- `./mvnw test` passed against local PostgreSQL. Four tests ran with zero failures, errors, or skips. They covered the existing application context, a database round trip with generated ID and timestamps, email lookup and existence queries, and PostgreSQL rejecting a duplicate through `users_email_unique`. SQLSTATE `23505` was expected in the duplicate test. Test transactions roll back. Flyway validated V1 and reported the schema up to date.

## Step 4 — Registration and authentication — 28 November 2026
- Added the auth feature package with the REST controller, request and token DTOs, authentication service, JWT issuer, and security configuration. Added the current-user controller and profile DTO in the user package. The Flyway V1 schema supports the milestone as written.
- Registration returns 201 with the public profile. It trims and lowercases the email, validates input, BCrypt-hashes the password, and assigns USER. The PostgreSQL unique constraint decides concurrent conflicts, mapped to 409 after the repository transaction rolls back. An existence precheck could give an earlier answer but would still need this constraint. Invalid input returns 400.
- Login returns 200 with a signed bearer access token or 401 for invalid credentials. BCrypt uses a per-password salt and deliberately costs CPU. It accepts at most 72 UTF-8 bytes here. Spring Security validates HS256 signatures, issuer, expiry, subject, and role without HTTP sessions. A shared signing key is simple for one application. Asymmetric keys would let independent services verify tokens with only a public key. Role changes take effect for authorization when a new token is issued or the old one expires. Server-side sessions could provide immediate revocation at the cost of tracking session state.
- USER and ADMIN can read their own profile with GET /api/v1/users/me. Requests without a valid bearer token get 401, and authenticated users without the required role get 403. The admin route namespace requires ADMIN. Admin endpoints and refresh tokens are pending.
- Added the Spring Boot resource-server starter, JWT properties, and settings in .env.example. Set JWT_SECRET locally to a random Base64 key generated with `openssl rand -base64 32`. JWT_TTL is an optional ISO-8601 duration and defaults to PT15M. Keep the key in the ignored .env or the IntelliJ run configuration.
- `docker compose config --quiet` passed, and `docker compose up -d --wait` confirmed PostgreSQL was healthy. The complete `./mvnw -o test` suite used PostgreSQL 17.12, the local database variables, a temporary Base64 signing key, and a 15-minute expiry. Flyway validated V1. The result was 10 tests with zero failures, errors, or skips: six auth API tests, three repository tests, and one startup test.
- The API tests used MockMvc with the security filters enabled. They covered registration and login, exact and case-variant duplicates, concurrent duplicates, invalid inputs and credentials, BCrypt verification and response field exclusions, valid and rejected tokens, and USER/ADMIN access. A duplicate leaves the original account usable. Tests removed their own randomly named API fixtures, and repository tests rolled back.
- Fresh database bootstrap and CI remain unverified. Refresh tokens, immediate token revocation, and admin business endpoints remain pending.

## Step 5 — Wallet management — 28 November 2026
- Added Flyway V2 and the wallet entity, repository, service, controller, and response DTOs in `com.ledgerflow.wallet`. V2 backfills one wallet for each existing user in the same migration as the table creation.
- Wallets have independent UUIDs and a unique user foreign key. The foreign key prevents deleting a user while their wallet exists. A shared user/wallet primary key would save an index at the cost of coupling their identities. PostgreSQL supplies the zero balance, INR, and insert timestamps, with checks for nonnegative balance and INR currency. Balances use BIGINT paise and Java long. Future balance writes will maintain `updated_at`.
- Registration owns the transaction and flushes the user first for precise duplicate-email handling. Wallet provisioning requires an active transaction, so a failure rolls both inserts back. A database trigger could enforce provisioning for other writers but would hide the behavior from the application flow. The unique constraint enforces at most one wallet in the database. The migration and registration provide the corresponding wallet.
- `GET /api/v1/wallets/me` and `GET /api/v1/wallets/me/balance` resolve the owner from the signed JWT subject for USER and ADMIN. A missing wallet returns 404. The wallet API is read-only.
- Flyway applied V2 to local PostgreSQL 17.12 during implementation. The verification run confirmed the Compose database was healthy and Flyway validated V1 and V2. With the database variables and a temporary JWT signing key set, `./mvnw -o test` passed 15 tests with zero failures, errors, or skips: eight auth and wallet API tests, three wallet database tests, three user repository tests, and one startup test.
- The API tests verified automatic zero-INR wallet provisioning, rollback of both flushed inserts on an injected provisioning failure, owner-scoped reads even when another real user's ID is supplied, and rejection of anonymous reads and balance writes. Existing authentication and user persistence tests passed.
- The database tests assert that PostgreSQL rejects a second wallet for the same user and a negative balance update through the named constraints. A rollback-only schema runs the V1 and V2 SQL scripts with two existing users and verifies the resulting two zero-INR wallets and initial timestamps. A full fresh-instance bootstrap and CI remain unverified.

## Next milestone
Design the ledger and balance-changing operations. Top-ups, transfers, and ledger entries are pending.

## Local shutdown/resume
Stop foreground Spring Boot with Ctrl+C, then `docker compose stop`, quit Docker Desktop if desired. Resume Docker Desktop and run `docker compose up -d`. Export the database variables and JWT_SECRET before running `./mvnw spring-boot:run`. Never use `docker compose down -v` unless explicitly authorized to delete data.

## Milestone update template
- Date / milestone:
- Changes and files:
- Decisions and alternatives:
- Verification commands/results (including skipped tests):
- Remaining issues:
- Next approved step:
