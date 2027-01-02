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

### Filter by status

`?status=` lists the payments of one state. It is there for operators, who mostly look for
what went wrong. Three kinds of states behave differently:

- Payments under way are few, and the index `payment_open_idx` already holds them.
- `FAILED` and `COMPENSATED` are few among very many. V14 adds a small partial index with
  only those, so a completed payment costs nothing extra to write.
- `COMPLETED` is nearly everything, so walking the primary list finds a page of them soon.

For Postgres to use a partial index, the state must stand in the query as a literal, not as a
bind variable. It comes from our enum, never from the caller's text.

Tried on 31 December 2026 with 400,000 payments of two tenants, one in 3,000 failed: a page of failed
payments took 0.8 ms. Without the index it took 105 ms, and 39 ms with a bind variable in a generic
plan. The index took 16 kB, the one on `(tenant_id, id)` 27 MB.

There is no filter by type: it would need an index that every payment has to maintain.

## Alternatives

Offset pagination becomes increasingly expensive and changes position as new
rows arrive. A global sequence would impose ordering infrastructure without
making sequence allocation order equal commit order. Neither is needed for
this bounded, tenant-specific browsing view.
