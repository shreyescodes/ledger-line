# ADR-0037: Metrics are chosen so that they stay true during a fault

- **Status:** Accepted
- **Date:** 2026-12-29
- **Stage:** 8

## Context

Alerts and dashboards are needed most when something is broken, and that is when the usual
metrics are least reliable. A stuck consumer stops updating its own lag. A failed query
leaves the last good number in place. A counter that appears with its first error hides that
error. And "failed payments" says little if a customer without money counts the same as a PSP
that is down.

## Decision

1. **A finished payment has an outcome:** `COMPLETED`, `REFUSED` (we or the ledger said no),
   `DECLINED` (the PSP or a bank said no) or `UNAVAILABLE` (nobody said no, it just didn't
   happen in time). Only the last one is an outage, and only that one counts against an SLO.
2. **Counted after the commit.** A transaction that is rolled back leaves no trace in the
   metrics, and an answer that arrives twice counts once.
3. **All series exist from the start, at 0.** Prometheus only sees growth between two
   scrapes, so the first error must not also be the first time it sees the series.
4. **What isn't finished is read from the database,** by a job every few seconds: open
   payments by state and the age of the oldest, incidents, breaks, and up to when everything
   is reconciled. If the query fails, the value is NaN and not the last number. If it neither
   fails nor answers, because a table is locked, the value expires after a minute or two
   (`Reading` in `libs/common`).
5. **The broker is asked for the consumer lag,** not the consumer. `events_delay_seconds`
   adds how long events took from the fact to their effect, including the wait in the outbox.
6. **Buckets, not percentiles.** Percentiles that each instance works out for itself can't be
   combined. How many requests took less than 250 ms can simply be added up.
7. **Tags have a few fixed values.** No tenants, accounts or payments, and no failure codes,
   because the PSP can invent new ones. Those are in the logs: one line per finished payment.

## Alternatives considered

- **Counting transitions instead of querying the database.** It costs nothing at read time,
  but open payments would be the difference of counters that start at 0 after every restart.
- **Querying while Prometheus scrapes.** If the database hangs, the scrape times out, and all
  other metrics of the service are lost as well.
- **Kafka's own `records-lag`.** The consumer reports it about itself, and only when it
  fetches. `LedgerEventsIntegrationTest` holds a consumer up to show the difference.
- **An exporter for Kafka.** It would do the same as our job, as one more container.

## Consequences

- Every instance reports the numbers from the database for the whole service. Queries have
  to take their `max`, not their `sum`.
- `payment` has one more partial index. It only covers open payments, but every step of a
  payment has to maintain it. Stage 10 measures what that costs.
- `events_lag` is reported by the service that consumes. If the whole service is down it is
  missing, and the alert on `up` has to catch that.
- A dashboard can undo all this: Grafana's number panels show the last value a series had,
  even if the series has ended. Ours ask with `or vector(NaN)` and then say "unknown". The
  [fault drill](../results/stage-8-local-run.md) found this, and the value that didn't expire.
- Proven by `ReadingTest`, `PaymentMetricsIntegrationTest`, `ReconciliationMetricsIntegrationTest` and
  `LedgerEventsIntegrationTest`.
