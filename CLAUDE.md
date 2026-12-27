# CLAUDE.md

Rules for any AI assistant working in this repo. They replace section 0 ("HOW WE WORK") of ledgerline.md. Sections 1 to 9 of ledgerline.md still apply. Personal context lives in CLAUDE.local.md, which is not committed.

## Read first
- ledgerline.md: goal, stack, invariants (section 4), services, stage plan.
- DOMAIN.md: the money model and worked examples.
- docs/adr/: accepted decisions. Never contradict one without a new ADR that supersedes it.
- README.md: current stage and measured results.

## Build and test
- `./gradlew build` runs formatting, Error Prone, unit, architecture and integration tests. Run it before calling anything done.
- `./gradlew spotlessApply` fixes formatting. Integration tests need Docker (Testcontainers).
- `make up`, `make smoke` and `make down` run the local stack. Run `make lock` after any dependency change.
- Replay a failing property test with `./gradlew test -Dproperty.seed=<seed> -Dproperty.tries=1`.

## Versions
- JDK 25 toolchain. Spring Boot and everything it manages come from `gradle/libs.versions.toml` and the Boot BOM (ADR-0007).
- No new dependency or version bump without asking. A bump is its own ticket and its own commit.
- Use only APIs, annotations and properties that exist in the pinned versions. If unsure, say so and name the doc page to check.
- New HTTP clients use RestClient, not RestTemplate.

## Architecture (ADR-0008, enforced by ArchUnit)
- Packages under `dev.ledgerline.<service>`: domain, application, adapter, config. Layers point inwards.
- domain is plain Java: no Spring, Jakarta, Jackson, Hibernate or jOOQ.
- No service depends on another service, at build time or in code.
- Money is long minor units plus an ISO currency code. No float or double in domain (ADR-0002).
- Time comes from an injected Clock. Only config reads the system clock.
- The ledger hot path is plain SQL through JdbcClient (ADR-0012).

## Who writes what
- The developer writes domain and application logic: posting rules, idempotency, state machines, saga transitions, outbox relay and consumer logic. Mark each such spot `TODO(human)` with what to write and what to weigh, then stop.
- The assistant may write Gradle and Compose config, CI, test fixtures, scaffolding, and anything listed under Mastered in progress.local.md.
- When the developer says done: run `./gradlew build`, then review the diff for correctness, concurrency, data integrity, security and tests, quoting file and line.

## Definition of done
- Done means proven by automated tests or command output. Never "should work".
- Every number in any doc comes from a saved run under docs/results/, with the raw output and the machine described.
- Any decision someone could question gets an ADR from docs/adr/template.md.
- Small conventional commits. At the end of each stage, update the README stage table and tag v0.N.

## Failure drills
Planned at each stage, found and fixed by the developer: a concurrent double spend on one account; the same Idempotency-Key sent 50 times at once; the relay killed mid-batch; duplicate and out-of-order Kafka events; a consumer crash after the write but before the offset commit; a PSP timeout handled as an unknown outcome, never a blind compensation; a bad Flyway migration; a Postgres restart.
