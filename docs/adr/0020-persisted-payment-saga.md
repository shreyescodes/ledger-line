# ADR-0020: A payment is a saved state machine that any worker can resume

- **Status:** Accepted
- **Date:** 2026-12-25
- **Stage:** 5

## Context

A payment touches three systems that share no transaction: our database, the
ledger and the PSP. The process can die between any two steps, and a call can
fail without telling us whether it worked. [ADR-0006](0006-psp-timeouts-are-unknown-outcomes.md)
fixed what may happen then. This ADR is about how the service keeps that promise.

## Decision

1. **The payment row is the saga.** It holds the state of DOMAIN.md §7.2 and what
   the next step needs. There is no separate workflow engine.
2. **A step is: call, then save.** No database transaction is open during a call.
   Each result is saved only if the payment is still in the state the step
   started from. Otherwise somebody else was faster, and this worker stops.
3. **Every call can be repeated.** Hold, capture, post and void use idempotency
   keys made from the payment id, and the PSP uses the payment id itself. After a
   crash the step runs again and gets the same answer.
4. **The one exception is saved before the call.** `PSP_SUBMITTED` means "we are
   about to send this". Found after a crash, it becomes `PSP_UNKNOWN`: the
   service asks what happened and never sends the payment again.
5. **A due time is also a lease.** `next_attempt_at` says when somebody should
   look at the payment. Whoever takes it first moves that time one minute ahead
   (`FOR UPDATE SKIP LOCKED`). If they die, it becomes due again by itself.
6. **Passed checks are saved before funds are held.** If the checks ran again
   after the hold was made and said no this time, the payment would fail and
   nobody would release the hold.
7. **The database guards the history.** A trigger refuses transitions that
   aren't in `payment_state_rule` and writes each one to `payment_transition`
   (I14). A test compares the table with the enum in the code.
8. **What doesn't add up becomes an incident, not a guess.** If the PSP executed
   a payment and the ledger refuses to post it, the payment stops where it is and
   a row in `incident` tells a person.
9. **Holds of payments have no expiry in the ledger.** payment-service gives up a
   queued payment after 24 hours and voids its hold itself. The ledger can't know
   whether the PSP has seen the payment.

## Alternatives considered

- **A workflow engine (Temporal, Camunda).** It would bring retries, timers and
  history. It would also be one more system to run, for one linear saga whose
  hard part, the unknown outcome, stays ours either way.
- **Choreography through Kafka events.** No service would have the whole picture,
  and "where is this payment?" would have no single answer.
- **Holding a row lock during the calls.** Simple and exclusive, but a slow PSP
  would use up the connection pool, and a crash would forget what was sent.

## Consequences

- A payment interrupted by a crash rests until its lease runs out, up to a
  minute, unless a webhook wakes it earlier.
- The ledger forgets idempotency keys after 7 days. payment-service must not be
  down for longer than that between posting a payment and saving that it did.
- Incidents are only rows in a table for now. Stage 8 adds alerts and Stage 9 a
  screen.
- After the polling budget of 30 minutes the payment is marked as escalated and
  keeps its hold. Reconciliation takes over from there in Stage 6. Until then
  only a webhook can still settle it.
- Proven by `PaymentSagaIntegrationTest` and by `PaymentCrashTest`, which kills
  the real process with `SIGKILL` in the middle of its payments. See
  [stage-5-local-run.md](../results/stage-5-local-run.md) and
  [stage-5-ci.md](../results/stage-5-ci.md).
