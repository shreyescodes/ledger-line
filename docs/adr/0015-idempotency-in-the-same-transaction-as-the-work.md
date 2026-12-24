# ADR-0015: Idempotency keys commit in the same transaction as the work

- **Status:** Accepted
- **Date:** 2026-12-24
- **Stage:** 3

## Context

Clients retry. A response can get lost after the ledger committed, and the
payment saga retries every step until it gets an answer (DOMAIN.md §7.3).
Invariant I6 asks for: same key and payload, same response, one effect; same
key and a different payload, 422; concurrent duplicates, one runs and the
others wait or get 409. I7 makes Postgres the authority.

The hard part is the gap between "the work is done" and "the key says so". If
those are two commits, a crash between them makes the retry either repeat the
work or wait for an answer that never comes.

## Decision

1. **Every write needs an `Idempotency-Key` header**: accounts, transactions,
   transfers, and hold authorize, capture and void. Without a usable one the
   answer is 400. Keys are scoped to the tenant.
2. **One database transaction** claims the key, does the work and stores the
   response (`IdempotentRequests`). They commit together or not at all.
3. **The primary key does the locking.** The claim is an
   `INSERT ... ON CONFLICT DO NOTHING` on `(tenant_id, key)`. A concurrent
   duplicate waits in that insert until the first request commits, then replays
   its response. If the first one rolls back, the duplicate owns the key and
   does the work.
4. **The wait is limited** (`ledger.idempotency.max-wait`, 5 seconds). After
   that the duplicate gets 409 with `Retry-After`. The limit covers only the
   claim, not the row locks that a posting takes later.
5. **A fingerprint detects reuse.** SHA-256 over the method, the path and the
   parsed body. Whitespace and field order don't matter. Null fields are left
   out, so adding an optional field doesn't break retries during a deployment.
   A different fingerprint gets 422.
6. **Refusals are stored too** (such as insufficient funds). Otherwise a
   delayed duplicate of a refused hold could succeed after the saga had already
   failed the payment, and that hold would never be released. The work runs
   inside a savepoint, so a refusal undoes anything it had written.
7. **Everything else rolls back and is not stored**: contention (409),
   malformed requests (400) and server errors (5xx). A retry starts afresh.
8. **Keys live for at least 7 days** (`ledger.idempotency.ttl`). That is longer
   than every automatic retry in DOMAIN.md §10. A job deletes expired keys in
   batches. A key stays valid until it is actually deleted.
9. **Replays are marked** with `Idempotency-Replayed: true`. The stored body is
   text, so a replay is byte for byte the first response.

The status codes follow the IETF draft
([draft-ietf-httpapi-idempotency-key-header-09](https://www.ietf.org/archive/id/draft-ietf-httpapi-idempotency-key-header-09.html),
November 2026, not yet an RFC). The draft makes the header a quoted string;
the ledger accepts the bare form as well.

**The transaction belongs to the posting strategy.** A posting now runs inside
a larger transaction, and Spring silently ignores the isolation level of a
transaction that joins an open one. For the serializable strategy that would
switch its overdraft protection off. So `PostingStrategy` also provides
`inTransaction`, retries always restart the outermost transaction, and joining
a transaction at another isolation level throws.

## Alternatives considered

- **Commit an IN_PROGRESS row first, then do the work, then complete it.**
  Needed when the work spans systems, as in payment-service (Stage 5). Here it
  would only add stuck keys after a crash and a recovery job to clear them.
- **Advisory locks.** Every code path has to remember to take them, and at
  SERIALIZABLE the snapshot is taken before the wait ends, so the winner's row
  stays invisible.
- **Answer 409 to every concurrent duplicate at once.** Simpler, but it pushes
  a wait of a few milliseconds onto every client.
- **Redis as a fast path.** One more place to be wrong, for no measured need.
  Stage 10 can revisit it. Postgres stays the authority either way.
- **Unique `reference` on transactions.** It stops a double posting, but it
  can't return the original response or tell a retry from a reused key.

## Consequences

- A duplicate holds a pooled connection while it waits. That can't deadlock,
  because the request it waits for already has its own connection. A client
  that floods one key can still use up the pool until rate limiting arrives
  (Stage 5).
- Each write costs extra round trips: the claim, the savepoint and the stored
  response. The Stage 2 benchmark calls the strategies directly and doesn't
  include them. Stage 10 measures the full path.
- One key covers one request, not one payment. The saga must derive a key per
  step, for example `<payment id>:hold` and `<payment id>:capture`.
- After the TTL, a repeated authorize would create a second hold. A repeated
  capture or void can't do harm, because a hold is resolved only once.
- Proven by `IdempotencyIntegrationTest` (all three strategies, a killed
  database connection, refusals, expiry) and `IdempotentApiIntegrationTest`
  (50 concurrent retries of every kind of write). See
  [stage-3-local-run.md](../results/stage-3-local-run.md) and
  [stage-3-ci.md](../results/stage-3-ci.md).
