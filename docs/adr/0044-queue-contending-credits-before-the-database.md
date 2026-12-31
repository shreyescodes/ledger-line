# ADR-0044: No queue for credits in front of the database

- **Status:** Rejected. We built it, [measured it](../results/stage-10-local-run.md#the-queue-for-credits-compared-in-turns) and removed it
- **Date:** 2027-01-01
- **Stage:** 10

## Context

Every posting to an account locks its one balance row until the commit. When many payments go to
the same account, they wait for that row, and each waits with a database connection in its hand. The
pool runs empty, and requests that have nothing to do with the busy account wait as well.

The idea was to let these postings wait inside ledger-service, one queue per credited account, before
they take a connection. The locks in Postgres stayed as they were, so the books were never at risk.
The code is in commit `73ce4a3`.

## Decision

Ledgerline has no such queue. We said before measuring: if it doesn't win the comparison, it goes.

| 32 runs in turns | Queue off | Queue on |
|---|---:|---:|
| Payments to one merchant, accepted/s | 96 | 78 (not a clear difference) |
| Payments to one merchant, p95 | 304 ms | 419 ms |
| Unrelated postings beside a busy account, p95 | 240 to 352 ms | 23 to 25 ms |

- **It doesn't raise the limit.** One row still takes one posting after the other.
- **It slowed down the payments it was meant for.**
- **It did protect the others,** which is worth having. But it is a second waiting line beside the one in
  Postgres, with a timeout of its own, and it only knows the postings of its own instance.

What limits us is that one row takes all the postings. The account for fees is such a row for every tenant, so
that is where we start ([ADR-0047](0047-the-account-for-fees-has-several-balances.md)).

## Also tried

Writing balance, posting and entries in a single SQL statement was slower in the one run we made, so we
took that back too. One run is thin evidence, see
[the results](../results/stage-10-local-run.md#rejected-experiment).

## Consequences

- One busy merchant can still slow down others, because its waiting payments use up the connections. If that
  shows up in practice, limit how many connections one account may hold.
