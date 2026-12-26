# ADR-0025: Reconciliation is one restartable batch job per tenant and day

- **Status:** Proposed
- **Date:** 2026-12-26
- **Stage:** 6

## Context

A run downloads a file, imports it, reads the ledger, asks payment-service about
gaps, matches, posts to the ledger and closes the day. It can be stopped anywhere:
by a crash, by another service that is away, or by a bad file. Then it must go on
without losing a difference or posting an amount twice. The brief asks for Spring
Batch.

## Decision

1. **A job instance is a tenant and a day.** Starting it again after a failure
   goes on with the step that didn't finish, behind the last saved chunk.
2. **Days are strictly in order per tenant.** What one day leaves open, the next
   one looks for. A tenant's first day can be any day. A failed day blocks the
   later ones of that tenant, and nobody else's.
3. **A Postgres advisory lock lets one run at a time work on a tenant.** It
   belongs to a connection. If the process dies, Postgres frees it, which a row
   that says "running" can't do. Whoever has the lock knows that a run still
   marked as started is dead, and takes it over.
4. **The file is checked completely before any line is used:** header, every
   value, the promised number of lines, UTF-8. Its SHA-256 is saved, and a retry
   with another file is refused. Half of one file and half of another would be
   nobody's file.
5. **Two kinds of steps.** Steps that only use our database save their work and
   their position in one transaction. Steps that call other services have no
   transaction open while they wait. They may repeat a chunk after a crash, so
   everything they do can be done twice without a second effect.
6. **Postings are saved before they are sent.** Each has a fixed reference, such
   as `settlement-2026-11-01-INR` or `park-<break id>`. Before sending one we ask
   the ledger for the reference, and we use it as the idempotency key too. The key
   covers a lost answer. The question covers a retry after the ledger has
   forgotten the key.
7. **A day closes only if its sums work out:** opening + booked − settled −
   parked = closing, per currency. A database check enforces it (I18).
8. **A failed call is tried up to four times**, with growing pauses. After that the
   run stops, and the schedule tries again every 10 minutes from 06:00 to 23:00
   UTC.

## Alternatives considered

- **One big transaction per day.** Simple to restart, but it would stay open
  while we wait for other services, and it can't include the ledger's posting.
- **Our own loop with a saved position.** Less to learn than Spring Batch. We
  would have written restart, chunking and history ourselves.
- **A lock row with a timeout.** A long pause could let a second run start while
  the first one is still alive.

## Consequences

- The lock uses one database connection for as long as a run takes.
- Spring Batch doesn't restart a run that a crash left as "started", or one whose
  last commit is in doubt. `BatchDayRun` handles both, which is only safe because
  of the lock and because every step can be repeated.
- The ledger takes at most 10^12 minor units per entry. A payout above that (10
  billion rupees in a day) would be refused, and the day would stay `FAILED`.
- What is booked on a day after that day was read is never compared. That is why
  only finished days are allowed (ADR-0024).
- Proven by `RestartIntegrationTest`, which breaks every external call in four
  ways and compares the result with an undisturbed run, and by
  `ReconciliationCrashTest`, which kills the real service in each phase.
