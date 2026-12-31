# ADR-0041: Recent payments use tenant-scoped cursor pages

- **Status:** Accepted
- **Date:** 2026-12-31
- **Stage:** 9

## Context

The dashboard needs a bounded initial list and a way to load older payments.
The existing list by PSP reference is for reconciliation and requires a different
scope. The payment table grows without bound and belongs to many tenants.

## Decision

Expose `GET /v1/payments/recent` under the `payments:read` scope. Read through
the normal tenant-scoped transaction and row-level security, with an explicit
tenant predicate. Return at most 100 items, in descending UUIDv7 order; fetch
one extra row to decide whether to return an exclusive `nextCursor`. The unique
key on `(tenant_id, id)` supports the query: Postgres reads it backwards. (V12
added a second index in the other direction, and V13 drops it again.)

The cursor identifies a position, not a snapshot or a delivery guarantee.
UUIDv7 gives an approximate creation order, but concurrent transactions can
commit in a different order, and clocks can differ. A payment committed late
can therefore be missed by an ongoing page traversal. Reloading the first page
can discover recent late commits; a reliable live feed needs its own design
and cannot treat this cursor as a gap-free event offset (ADR-0011).

## Alternatives

Offset pagination becomes increasingly expensive and changes position as new
rows arrive. A global sequence would impose ordering infrastructure without
making sequence allocation order equal commit order. Neither is needed for
this bounded, tenant-specific browsing view.
