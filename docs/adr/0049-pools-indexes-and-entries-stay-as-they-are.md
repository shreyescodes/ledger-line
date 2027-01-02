# ADR-0049: Connection pools, indexes and the table of entries stay as they are

- **Status:** Accepted
- **Date:** 2027-01-02
- **Stage:** 10

## Context

Three usual ways to make a database faster are a larger connection pool, more or fewer indexes, and splitting a
large table into partitions. The plan for this stage names all three. Each makes something else worse, so each
needs a measurement that calls for it. We looked at the
[waits for a connection](../results/stage-10-local-run.md#waiting-for-a-connection) and at the
[tables after the load tests](../results/stage-10-local-run.md#tables-and-indexes-after-the-load-tests).

## Decision

- **The pools keep 10 connections,** which is Hikari's default. Payments waited about 1 ms or less for one in
  ledger-service, at the median. Only 32 clients that post straight to the ledger had to wait, and in our system
  nobody does that.
- **No index is added or removed.** A posting and a page of a statement read through indexes only. The indexes
  that the load didn't use keep values unique, or serve audits and reconciliation.
- **`entry` isn't partitioned.** With 2 million entries, a page from the middle of the longest statement takes
  about a millisecond.

## Alternatives considered

- **A larger pool.** If the connections wait for one busy row, more of them only make that line longer. It could
  help requests that have nothing to do with the row. Not tried.
- **Partitions by month.** Old months could then be moved away as a whole. But a unique constraint must contain
  the column that a table is partitioned by. So `UNIQUE (account_id, account_seq)`, which keeps an account's
  entries in order without doubles, would hold only within a month.
- **Partitions by account.** They would keep that constraint. But nothing is slow that they would speed up, and we
  never delete entries.

## Consequences

- The alert [`DatabaseConnectionsUsedUp`](../runbooks/database-connections-used-up.md) fires when requests
  wait for a connection for about three minutes without a break. That is the time to look at the pool again.
- `entry` grows forever. Look at partitions again when its indexes no longer fit into memory, or when old entries
  must move to cheaper storage.
- The largest table is the outbox, not `entry`. Its published rows are deleted after seven days
  ([ADR-0017](0017-transactional-outbox-with-a-polling-relay.md)), so it grows with the load and not forever.
