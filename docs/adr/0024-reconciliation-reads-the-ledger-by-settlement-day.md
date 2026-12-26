# ADR-0024: Reconciliation reads the ledger over HTTP, by the day it recorded

- **Status:** Proposed
- **Date:** 2026-12-26
- **Stage:** 6

## Context

Reconciliation compares a PSP's file for one UTC day with the ledger. It needs
all of a tenant's transactions of that day, and it needs to find single ones by
reference. Services don't share databases (ADR-0009). And DOMAIN.md left a
question open: the ledger records a payment when it is posted, which can be the
day after the PSP executed it. Do transactions need a second date, an
`effective_at`?

## Decision

1. **The ledger gets a search:** `GET /v1/transactions` with either
   `recordedFrom` and `recordedBefore`, page by page, or `reference`. Each result
   has its entries with the type of each account, so the reader can see what
   moved PSP_CLEARING without knowing account ids.
2. **Pages follow (recorded time, id)**, not only the id. Two instances make ids
   from two clocks, and a page must never skip a transaction.
3. **No `effective_at`.** The ledger says when it learned something, and that
   never changes. The settlement file says which day the PSP counts it to.
   Reconciliation keeps both, and a payment on two sides of midnight is matched
   by its id, not by its date.
4. **Only days that are over are reconciled.** Then no new transaction can be
   recorded on a day that was already read. Tests and the local stack can switch
   this off.

## Alternatives considered

- **Build a copy from the ledger's events.** No load on the ledger. But then a
  lost or late event looks like a mistake of the PSP, and the check would no
  longer be against the books themselves.
- **Read the ledger's database.** Fastest, and it ties two services to one
  schema.
- **`effective_at` on every transaction.** Needed once statements have to show
  business dates. For matching it adds a second date that can be wrong.

## Consequences

- A day's transactions are read once, in pages of 500. How long that takes for
  many payments is not measured yet (Stage 10).
- A transaction that commits after midnight but got its timestamp before could
  be missed if a run started in that moment. The schedule starts at 06:00 UTC.
  Whoever starts a run by hand seconds after midnight takes that risk.
- The search needed two new indexes on `ledger_transaction`.
