# ADR-0044: Batch the posting while balances are locked

- **Status:** Accepted
- **Date:** 2026-12-31
- **Stage:** 10

A merchant receiving many payments shares one balance row. The ledger locks
that row before applying the business rules and assigning each entry its
position in the account statement. The direct k6 probe isolates that contention
from the payment saga. Its distributed and hot profiles differ only in how
many merchant accounts receive the transfers.

Use one PostgreSQL statement for the ordered-lock strategy's balance updates,
transaction row and entry rows. The database updates the locked balance rows
in a set and returns their IDs. The posting inserts only if all expected
balance rows were updated. The entry insert consumes the transaction ID
returned by the preceding write. The adapter checks the inserted entry count.
Values are bound as JDBC parameters.

PostgreSQL's data-modifying common table expressions run in one statement.
`RETURNING` communicates the affected rows between the writes. The Spring
transaction still owns the row locks and includes the hold resolution,
idempotency response and outbox append when those apply. The database's deferred
balance constraint still checks the transaction at commit. The optimistic
strategy retains its version and hold checks, and the serializable strategy
retains its isolation level. Those two strategies also use the grouped
transaction and entry insert after updating their balances.

The hot account still has a single history. Splitting balances across buckets
would require new rules for the account sequence, statements, refunds and
event ordering. The batch keeps those contracts and reduces the work done
while competing requests wait on the lock. It leaves the database schema and
existing rows intact.

Evidence and the scope of the measured effect are in the
[local performance run](../results/stage-10-local-run.md).

[PostgreSQL 18 documentation on data-modifying CTEs](https://www.postgresql.org/docs/18/queries-with.html#QUERIES-WITH-MODIFYING)
