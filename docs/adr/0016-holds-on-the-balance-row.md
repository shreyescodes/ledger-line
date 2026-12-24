# ADR-0016: Holds live on the balance row and take the hold lock first

- **Status:** Accepted
- **Date:** 2026-12-24
- **Stage:** 3

## Context

[ADR-0004](0004-holds-as-reservations.md) decided what a hold is: a
reservation without entries, resolved exactly once. This ADR decides how it
stays correct when holds, captures, voids, expiry and direct postings hit the
same account at once, under any of the three posting strategies
([ADR-0014](0014-ordered-row-locks-prevent-overdrafts.md)).

## Decision

1. **`account_balance.held`** stores the sum of the account's ACTIVE holds, next
   to `raw_balance`. Available is `ledger - held`, read from one row.
2. **Postings check `available`, not `ledger`**, in `PostingRules` and in the
   database's `CHECK`. A direct debit can't spend held money.
3. **A capture is a posting that also releases its hold.** It goes through the
   configured strategy as one read-check-write. The transaction must take
   between one minor unit and the held amount out of the held account. The rest
   becomes available again.
4. **Lock order: the hold's row first, then balance rows in account-id order.**
   Postings never lock holds, and authorize only inserts one, so no cycle is
   possible.
5. **Authorize, void and expiry always lock the balance row**, whichever
   strategy postings use. That is safe next to all three: `OPTIMISTIC` compares
   `held` as well as `version`, and `SERIALIZABLE` fails with 40001 when a row
   it is about to write has changed since it was read.
6. **The version doesn't move for holds.** It counts entries, and statements
   rely on that.
7. **The state machine is enforced twice**: in `Hold`, where each transition
   returns a new value or throws, and by a trigger that refuses any change to a
   resolved hold and any edit of an active one. The app role can update only
   the status, the time and the capturing transaction.
8. **Expiry is opt-in.** Without `expiresAt` a hold never expires, and a
   `CHECK` makes sure of it (I15). A job expires due holds, each in its own
   transaction. Until it does, the hold still reserves the money and can still
   be captured.

The verifier gains two checks: `held_matches_active_holds` and
`captures_within_holds`.

## Alternatives considered

- **Sum the active holds on every read.** Nothing to keep in step, but every
  posting would run an aggregate, and new holds could slip in between the sum
  and the write.
- **A trigger that maintains `held`.** Hides a balance change from the code that
  reasons about it, and the optimistic strategy couldn't see it coming.
- **Release first, then post, as two steps.** Locks the held account before the
  others and breaks the account-id order, so captures and postings could
  deadlock.
- **Bump `version` for holds too.** The optimistic check would need only one
  column, but versions would no longer equal entry counts.

## Consequences

- Holds on a hot account queue on the same row as its postings. That is part of
  Stage 10's hot-account problem.
- Before the saga submits a payment to the PSP, its hold must have no expiry.
  Stage 5 either authorizes without one or adds an operation that clears it.
  The trigger refuses such an edit today.
- Proven by `HoldTest`, `HoldsIntegrationTest` (races under every strategy),
  `HoldPropertiesIntegrationTest` (random sequences against an independent
  oracle) and `LedgerSchemaIntegrationTest`. See
  [stage-3-local-run.md](../results/stage-3-local-run.md) and
  [stage-3-ci.md](../results/stage-3-ci.md).
