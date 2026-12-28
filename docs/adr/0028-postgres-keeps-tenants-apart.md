# ADR-0028: Postgres keeps tenants apart with row-level security

- **Status:** Accepted
- **Date:** 2026-12-28
- **Stage:** 7

## Context

Every table has a `tenant_id`, and until now every query had to remember its
`WHERE tenant_id = ...`. One forgotten condition shows one company's money to
another, and no test notices a query that nobody has written yet. Invariant I9
asks for row-level security, and the stage's goal is that even a deliberately
wrong query can't cross the line.

## Decision

1. **Each table has a policy** that lets the service's role see and write only
   rows with `tenant_id = current_tenant()`. Postgres adds that condition to every
   query, whatever the query says.
2. **`current_tenant()` reads the session setting `app.tenant_id`.** The service
   writes it each time it takes a connection from the pool, so what the
   connection's last user left behind never counts.
3. **Without a tenant a query fails.** The setting then holds text that is no
   UUID. An empty result would look like "nothing there", and reconciliation
   would believe it.
4. **In Java the tenant is a `ScopedValue`** (`TenantScope`). It is bound once,
   where work comes in: a request, an event, a job's next item. It ends with its
   block, can't be changed inside it, and doesn't leak to another thread.
5. **Foreign keys include the tenant.** Postgres checks a foreign key with the
   table owner's rights, which no policy limits. With a plain key a row could
   refer to another tenant's.
6. **A service refuses to start if the policies don't apply to its role.** They
   are skipped for superusers and table owners, so one wrong user name would
   switch everything off without an error.
7. **The queries keep their own `WHERE tenant_id`.** It makes them use the
   indexes, and either protection holds if the other one is missing.

## Alternatives considered

- **Only the condition in each query**, checked in review. This is what we had.
- **A schema or a database per tenant.** Stronger, and easy to delete or move one
  tenant. But migrations and connection pools then grow with the number of
  tenants, and the outbox relay would have to visit each.
- **`SET LOCAL` in each transaction.** It disappears by itself at the end, but
  statements outside a transaction would have no tenant.
- **A `ThreadLocal`.** The usual way. It must be cleared by hand, and a pooled
  thread that isn't cleared works for the wrong tenant.
- **Return nothing when no tenant is set.** See decision 3.

## Consequences

- Taking a connection costs one more round trip to the database. See
  [stage-7-isolation-cost.md](../results/stage-7-isolation-cost.md).
- **SQL injection gets around it**: injected SQL could set another tenant. All
  our queries use bind variables, and this protects against mistakes, not
  against somebody who can run SQL.
- **Unique keys still tell a little.** Who inserts an id that another tenant uses
  gets an error, and learns that it exists. Our ids are random UUIDs, and
  everything a client can choose is unique per tenant only.
- New tables are checked as well. `TenantTables` in the tests asks the database
  which tables exist and fails for one without policies or test data.
- Proven by a `TenantIsolationIntegrationTest` in each service: queries with no
  `WHERE` at all, on every table, as tenant A.
