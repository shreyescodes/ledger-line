# ADR-0029: Three database roles per service

- **Status:** Accepted
- **Date:** 2026-12-28
- **Stage:** 7

## Context

Row-level security doesn't apply to the owner of a table, so a service can't
connect as the role that runs its migrations. Until now three of the four did.
And some jobs really work for all tenants: the outbox relay, cleaning up old
keys, the invariant verifier, finding payments that are due.

## Decision

1. **`<service>_service` owns the tables** and runs the migrations, nothing else.
2. **`<service>_app` serves requests and events.** It sees one tenant at a time
   and has only the privileges its code uses, down to single columns.
3. **`<service>_jobs` sees every tenant, and may change next to nothing.** It
   finds the work. Doing the work is then up to the app role, in the scope of the
   one tenant it is for.
4. **Only the type `EveryTenant` gives access to the jobs role.** It isn't a
   `DataSource`, so nothing gets it by accident. Each service's
   `ArchitectureTest` lists the classes that may use it.
5. **One script creates the roles**, and Compose runs it at every start, not only
   for an empty volume. It adds what is missing and sets the passwords, so
   existing databases get the new roles too.

## Alternatives considered

- **`BYPASSRLS` for the jobs role.** It is all or nothing, for every table that
  will ever exist. A policy per table shows in the migration what the role sees.
- **One role that switches with `SET ROLE`.** A single pool, but then any query
  could switch too.
- **Let the jobs role do the work as well.** Simpler code. A mistake in a job
  would then reach all tenants at once.

## Consequences

- Each service has a second, small connection pool.
- **A new kind of write needs a `GRANT` in its migration.** Forgetting it fails in
  the first integration test, because the tests use the same three roles.
- The three passwords are the same for all services in the local stack, to keep
  `.env` short. Anywhere else each role needs its own.
