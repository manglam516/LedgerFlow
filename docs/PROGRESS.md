# LedgerFlow — progress log
Baseline: 27 November 2026 | Estimated overall progress: 15% (informal, not measured).

## Completed or reported by user
- Phase 1 requirements and Phase 2 initial design agreed; schema/API are drafts.
- Spring Initializr project opened in IntelliJ IDEA; Maven, Java, Jar, Properties, group/package `com.ledgerflow`, artifact `ledgerflow`, version `0.0.1-SNAPSHOT`.
- User supplied POM: Spring Boot 4.2.0, Java target 21; Web MVC, Data JPA, Security, Validation, Flyway, Flyway PostgreSQL module, PostgreSQL runtime driver and related test starters. Verify actual POM before changes.
- Maven Wrapper reported 3.10.2, Java runtime 25.0.2, macOS ARM64. No global Maven or psql needed for current workflow.
- `./mvnw clean package -DskipTests` reported successful; target JAR generated. Tests were skipped, so this establishes build/packaging only.
- Docker CLI reported 29.8.2; `docker info` ran without errors. PostgreSQL 17 service started through Docker Compose, user reported success (compose ps output not supplied).
- Compose plan: service `postgres`, container `ledgerflow-postgres`, database/user `ledgerflow`, local development password matching app config, port `127.0.0.1:5432:5432`, named volume `postgres_data:/var/lib/postgresql/data`. Verify file rather than assuming exact contents. Local-only credentials must not be reused in production.
- `src/main/resources/application.properties` configured per user workflow: JDBC URL `jdbc:postgresql://localhost:5432/ledgerflow`, matching username/password, `spring.jpa.hibernate.ddl-auto=validate`, `spring.jpa.show-sql=true`, `spring.jpa.open-in-view=false`, Flyway enabled and `classpath:db/migration`. Migration directory already exists.
- `./mvnw spring-boot:run` successful: user supplied log lines showing `inMemoryUserDetailsManager`, Tomcat HTTP port 8080 and `Started LedgerflowApplication`. These lines alone do not independently confirm database connection/Flyway migration status. Default in-memory auth is temporary, not application auth.
- `docs/` created and user confirmed copying Engineering Blueprint PDF. Technology Guide PDF generated; copying it into repo not confirmed.

## Not implemented / not verified
No confirmed business logic, custom entities, users table migration, authentication, wallet operations, ledger, idempotency, concurrency safety, frontend, deployment, full tests or performance benchmarks. Do not infer these from generated starter files. Actual repository not inspected by this ChatGPT conversation.

## Pre-commit database configuration — 27 November 2026
- Changed `compose.yaml` and `src/main/resources/application.properties` to use `DB_NAME`, `DB_USER`, and `DB_PASSWORD`. Added a committable `.env.example` with a blank password and an ignored local `.env` with the existing development settings.
- One set of variables keeps the container and the host-run app aligned. Compose reads `.env` for substitution and requires nonempty values. For Spring Boot, export the variables before launching Maven or set them in the IntelliJ run configuration. The terminal workflow uses `set -a`, `source ./.env`, then `set +a` from the project root. Explicit export adds a launch step and keeps credential loading outside application code.
- `git check-ignore -v .env` confirmed the local file is ignored. `git ls-files --cached --others --exclude-standard -- .env .env.example` listed only `.env.example`. `docker compose config --quiet` passed, and a shell check confirmed all three variables were exported without displaying their values.
- The pre-commit scan found no match for the existing development password in Git-eligible files and no populated credential-like assignments in configuration or documentation, including the extracted text of both PDFs.
- Application startup, live database connectivity, and tests were outside this configuration check. The PostgreSQL volume was left intact. No commit or migration was created. Database verification remains the next milestone, pending approval.

## Resume here — first milestone only
1. Inspect existing files and Git status read-only. Report any discrepancies from this baseline. Explain plan and wait for user approval before modifying files.
2. If Docker is stopped, ask user to open Docker Desktop; from root run `docker compose up -d` when approved. Verify `docker compose ps` and `docker compose exec -T postgres pg_isready -U ledgerflow -d ledgerflow`. Readiness is not proof of authenticated SQL access; use `docker compose exec -T postgres psql -U ledgerflow -d ledgerflow -c 'SELECT current_database(), current_user;'` and inspect Spring/Flyway startup logs for app connectivity. Do not expose credentials. Container psql avoids host install.
3. Explain versioned Flyway migrations, schema ownership vs Hibernate validation, and proposed users schema (UUID PK, normalized unique email policy, password hash, role constraint, timestamps); discuss choices briefly. Inspect migration history/existing files before selecting filename (e.g., `V1__create_users_table.sql` if unused). Do not create other tables in this milestone without approval.
4. After approval, implement or guide user through migration; start app, verify migration history and actual users table/constraints in PostgreSQL, run relevant tests where feasible. Report failures/skips honestly. Never edit an applied versioned migration to change schema; add a new migration instead.
5. Update this log with evidence and next milestone (user entity/repository and registration/authentication design). Stop before advancing automatically.

## Git and GitHub setup — 27 November 2026
- The initial commit is `f9bd861` (`chore: initialize LedgerFlow backend and development environment`). The working tree was clean before this log update. Local `main` tracks `origin/main`, and both local refs resolve to `f9bd861fcd9fb059e548718aa8a39a450ba0f332`. The fetch and push URLs for `origin` are both `git@github.com:manglam516/LedgerFlow.git`.
- Verified that Git ignores `.env`, `target/`, logs, and IntelliJ and VS Code settings. The first-commit review covered 17 eligible files, including `.env.example`, the Maven Wrapper, Java sources, shared configuration, Markdown, and text extracted from both PDFs. The existing development password was absent. The two credential-pattern matches were runtime variable references in Compose and the Maven Wrapper.
- The initial push was completed through the IntelliJ terminal, as reported by the user. A live `git ls-remote` check could not resolve `github.com` from this session, so the GitHub ref was not independently verified.
- The PostgreSQL and Flyway milestone is recorded below.

## PostgreSQL verification and users migration — 27 November 2026
- Added `src/main/resources/db/migration/V1__create_users_table.sql` after schema approval. Flyway owns schema changes through versioned SQL. Hibernate remains in validation mode for future entity mappings.
- `users` has an application-supplied UUID primary key, a required display name that rejects empty and space-only values, a required canonical lowercase email of up to 254 characters with a unique constraint, and required text storage for the encoded password hash. Numeric identity keys would use smaller indexes. A case-insensitive index could retain email casing, while canonical storage makes equality checks straightforward and the unique constraint also covers concurrent inserts.
- The required text role defaults to `USER` and permits only `USER` and `ADMIN`. A PostgreSQL enum would add a separate type. Both required timestamps use `TIMESTAMPTZ` and default to `CURRENT_TIMESTAMP` on insert. Future write code will set `updated_at` on updates. A trigger could enforce that across multiple writers.
- `docker compose ps`, `pg_isready`, and an authenticated TCP `psql` query confirmed the local database was ready. Before migration, `public.flyway_schema_history` was the only application-schema table and contained zero rows.
- `./mvnw -o spring-boot:run` connected via Hikari to PostgreSQL 17.12, applied V1, and started successfully. A direct `psql` inspection with `\d public.users` confirmed all seven columns, their types and nullability, defaults, primary key, unique constraint, and three checks. The Flyway history query returned one successful row for version 1 and `V1__create_users_table.sql`.
- `./mvnw -o test` initially stopped before executing tests because the Surefire JUnit Platform provider (version 3.6.1) was missing from the local Maven cache. The retry with `./mvnw test` and Maven Central access passed. One Spring context test ran with zero failures, errors, or skips. Flyway validated V1 and confirmed the schema was up to date. Java entities, repositories, and authentication are deferred.

## User entity and repository — 27 November 2026
- Added `User`, `Role`, and `UserRepository` under `src/main/java/com/ledgerflow/user/`, with integration tests under the matching test package. Grouping by feature keeps the user module together inside the modular monolith.
- `User` maps to `public.users`. Hibernate assigns the UUID before insert, which lets Spring Data identify a new entity by its null ID. Constructor-assigned IDs would require explicit handling of new entity state. Role names are stored as text so enum order does not affect stored values. PostgreSQL supplies the insert timestamps, and Hibernate reads them back as `Instant`. This uses the same database clock as V1 and avoids duplicating timestamp defaults in Java.
- The repository exposes `findByEmail` and `existsByEmail` for canonical email values. The existence check gives callers an early answer. The database unique constraint guarantees that concurrent inserts cannot create duplicate emails.
- `./mvnw test` passed against local PostgreSQL. Four tests ran with zero failures, errors, or skips. They covered the existing application context, a database round trip with generated ID and timestamps, email lookup and existence queries, and PostgreSQL rejecting a duplicate through `users_email_unique`. SQLSTATE `23505` was expected in the duplicate test. Test transactions roll back. Flyway validated V1 and reported the schema up to date.
- Next milestone, pending approval, is registration design. Registration, authentication, JWT, and controllers remain deferred.

## Local shutdown/resume
Stop foreground Spring Boot with Ctrl+C, then `docker compose stop`, quit Docker Desktop if desired. Resume Docker Desktop and `docker compose up -d`, then `./mvnw spring-boot:run`. Never use `docker compose down -v` unless explicitly authorized to delete data.

## Milestone update template
- Date / milestone:
- Changes and files:
- Decisions and alternatives:
- Verification commands/results (including skipped tests):
- Remaining issues:
- Next approved step:
