# ADR-0026: Breaks are parked in suspense at once, and resolved by people

- **Status:** Accepted
- **Date:** 2026-12-26
- **Stage:** 6

## Context

Whatever differs between the PSP's file and the books becomes a break with one of
six reason codes. PSP_CLEARING should return to zero for each settled day (I18),
but nobody knows yet whose money a difference is. Some differences are only a
matter of time. And two sides of one payment can be days apart.

## Decision

1. **Items are matched by payment id and kind** (pay-in, pay-out, on us), and
   chargebacks by the PSP's chargeback id. The amount is compared, never used to
   find a partner. A line without our id is looked up by the PSP's reference.
2. **If the PSP lists a payment twice, the line that agrees with the books is the
   real one.** The other is the duplicate, whichever came first, on whichever day.
3. **An item on one side only waits two days** as `TIMING_DIFF`. Nothing is
   parked, because its amount still belongs in PSP_CLEARING. The same break then
   becomes resolved, `MISSING_IN_PSP` or `MISSING_IN_LEDGER`. If payment-service
   already knows that a payment won't be booked, there is no wait.
4. **Every other break parks its amount in SUSPENSE at once**, by one adjustment
   that is saved together with the break. Differences on us moved no money through
   the PSP, so nothing is parked for them.
5. **After giving up, the other side gets its own break**, which names the first
   one. The money is in suspense by then, so a person has to say that the two
   belong together.
6. **People resolve breaks in four ways:** move the amount to an account or to
   WRITE_OFF, offset two breaks that hold the same amount the other way round,
   correct the books, or accept a difference with nothing parked. Each needs a
   name and a note. PSP_CLEARING and SUSPENSE are refused as targets, because
   money moved there would only be hidden.
7. **A decision is saved first and posted afterwards.** If the ledger can't be
   reached, the break is `RESOLVING`, the API answers 202, and a background job
   finishes it. If the ledger refuses, for example because a wallet is empty, the
   break is open again and the refusal is in its history.
8. **The history can only grow.** Database triggers refuse changes and deletions.

## Alternatives considered

- **Leave differences in PSP_CLEARING until they are resolved.** Fewer postings,
  but the account would never be zero, and a new mistake would hide behind old
  ones.
- **Match by amount and date if the id is missing.** Finds more pairs, some of
  them wrong. A wrong match hides two mistakes.
- **Correct small differences automatically.** Common in practice. It needs
  limits that somebody signs off, so it isn't a default.

## Consequences

- One mistake of the PSP usually causes two adjustments: into suspense, and out.
- `MISSING_IN_PSP` is reported two days late, by design.
- The operator's name came from an `X-Operator` header, which anyone could fill in.
  Since Stage 7 it is the user from a verified token
  ([ADR-0030](0030-tokens-name-the-tenant.md)).
- Nobody has to approve a resolution a second time. A real company would want
  that above some amount.
