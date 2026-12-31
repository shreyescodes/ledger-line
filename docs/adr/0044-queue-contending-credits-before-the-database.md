# ADR-0044: Queue contending credits before the database

- **Status:** Proposed. The runs so far [don't show a gain](../results/stage-10-local-run.md#what-these-runs-dont-show)
- **Date:** 2026-12-31
- **Stage:** 10

All entries for a merchant share a balance row and a sequential statement.
A burst of credits can occupy JDBC connections while waiting for that row.
Those connections also serve unrelated ledger requests. The hot and distributed
k6 probes exercise the same ledger write with different recipient counts.

For the ordered-lock HTTP path, admit one credit posting per tenant and
receiving account at a time on each service instance. The admission happens
before the idempotency handler starts its Spring transaction. A posting with
several credited accounts acquires admissions in account ID order. Each queue
counts its current owner and waiters, and disappears when they leave. The
queue may refuse work after four seconds with the existing retryable
`posting-contention` response. A refused request has yet to claim its
idempotency key and can reuse it when retrying.

The normal database transactions, locks, balance checks, entry sequence and
outbox order remain authoritative. Requests arriving at different service
instances and work that enters through other service paths still synchronize
in Postgres. Optimistic and serializable strategies continue to use their
existing admission behavior.

The queue is **off by default** and switched on with
`ledger.posting.credit-admission-enabled=true`. It sits on the path of all
money, and no measurement shows a gain so far. There is also a reason to expect
a loss: a payment with a fee credits the tenant's one `FEE_REVENUE` account as
well, so with the queue all merchant payments of a tenant wait for each other,
whoever the merchant is. In Postgres they wait for that row too, but only from
its lock to the commit, while the queue covers the whole transaction. The first load tests used payments too small to have a fee.
The [comparison](../../load-tests/README.md) that decides is written and hasn't
been run. If the queue doesn't win it, the queue goes.

We tested a SQL batch for the balance, posting and entries. It regressed the
hot run and we reverted it. Physical balance buckets would need a new statement
ordering contract and a definition for balances when holds, refunds and
chargebacks cross buckets. The local queue keeps the account and statement
contracts and limits how much of one instance's JDBC pool a hot recipient can
occupy. Requests still serialize for one recipient. The optimization has the
most control over contention within a single replica.

See the [local performance run](../results/stage-10-local-run.md) for
end-to-end and direct-ledger observations.
