# ADR-0027: The settlement file decides about payments without an outcome

- **Status:** Proposed
- **Date:** 2026-12-26
- **Stage:** 6

## Context

A payment stays `PSP_UNKNOWN` if the PSP never tells us what became of it
(ADR-0006). After 30 minutes payment-service stops trying hard and hands it over.
The settlement file is the last source: the PSP pays for what it lists. But a file
can only prove that something happened. That something didn't happen is harder.

## Decision

1. **Reconciliation reports, payment-service decides.** It sends a finding to
   `PUT /v1/payments/{id}/settlement`: `SETTLED`, `NOT_YET` or `NEVER`. Only
   payment-service changes a payment, by the same saga steps as for a webhook.
2. **`SETTLED` needs a line with the same amount and currency.** The saga then
   posts the payment, and reconciliation reads the new transaction by its
   reference and matches it in the same run. That isn't a break.
3. **`NEVER` needs proof from every file that could have had the payment:** from
   the day it was created to two days after the PSP's deadline for executing it.
   If we didn't read one of these files, the answer stays `NOT_YET`.
4. **A line that contradicts the payment is not "never".** Then the PSP settled
   something. The payment stays unknown, the line becomes a break, and a person
   decides.
5. **Repeating a finding changes nothing**, so a restarted run can send it again.

## Alternatives considered

- **Publish the findings as events.** Looser coupling. But the run needs the new
  transaction before it can match, so it would have to wait for an answer anyway.
- **Fail unknown payments after a fixed time.** Simple, and it would release money
  that the PSP has moved. That is what "never compensate blindly" forbids (I15).

## Consequences

- A payment that never happened keeps its hold for two to three days if every
  other way to ask has failed.
- A payment from before a tenant's first reconciled day can stay unknown forever.
  The report counts unresolved payments, so it isn't forgotten.
- It relies on the PSP executing nothing after the deadline (ADR-0021) and on its
  files being complete within two days.
- Proven by `DaysIntegrationTest` and, with the real services, by
  `ReconciliationTest`.
