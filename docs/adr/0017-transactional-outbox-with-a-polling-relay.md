# ADR-0017: Events leave through an outbox table and a polling relay

- **Status:** Accepted
- **Date:** 2026-12-24
- **Stage:** 4

## Context

Other services need to know what the ledger did. Writing to Postgres and then
sending to Kafka are two steps, and a crash between them either loses the event
or announces something that was rolled back. Invariant I8 asks for a
transactional outbox and at-least-once delivery, and forbids claiming
"exactly-once".

## Decision

1. **The event is a row in `outbox`, written in the transaction that causes
   it.** Both commit or neither does. `Outbox.append` throws if no transaction
   is open.
2. **A relay in the same service publishes the rows**, polling every 200 ms, up
   to 500 events per batch. It sets `published_at` only after Kafka confirmed the
   event (`acks=all`). A crash in between sends the batch again: **events can
   repeat, but none is lost**. Consumers deal with repeats
   ([ADR-0019](0019-inbox-retry-topics-and-dead-letters.md)).
3. **The relay looks for rows with `published_at IS NULL`, never for rows after
   the last one it saw.** Sequence numbers are handed out before the commit, so a
   slow transaction can appear later with a lower number. A cursor would skip it
   for good.
4. **One relay works at a time**, through `pg_try_advisory_xact_lock`. Two at
   once could overtake each other. Postgres frees the lock when its holder's
   connection dies, so another instance takes over by itself.
5. **If an event fails, only the ones before it are marked.** The rest are sent
   again, even those Kafka already took.
6. **The key is the account id.** Entry events are appended after the account's
   balance row was locked or written, so the outbox has them in the order of the
   account's history. Each carries `accountSeq` (1, 2, 3 and so on, no gaps).
7. **The ledger doesn't need Kafka to run.** Without it the service starts, posts
   and collects events. `outbox_lag_seconds` shows how far behind it is.
8. **The database guards the table**: the app role may update only
   `published_at`, and a trigger refuses to delete an unpublished event.
   Published ones are deleted after 7 days.

## Alternatives considered

- **Send to Kafka inside or right after the transaction.** This is the problem
  described above.
- **Kafka transactions.** They make several Kafka writes atomic. They can't
  include a Postgres commit.
- **Change data capture with Debezium** (the brief's stretch goal). It reads the
  write-ahead log, so there is no polling and less delay. It also needs Kafka
  Connect, a replication slot that fills the disk when nobody reads it, and more
  to operate. The outbox table would stay the same, so we can still switch.
- **Several relays with `FOR UPDATE SKIP LOCKED`.** More throughput, but two
  events of one account could go out in the wrong order.

## Consequences

- An event arrives up to about 200 ms later than it could, plus the time its
  batch takes.
- Every posting writes one more row per entry, inside the row locks. That costs
  roughly 10 to 15% of throughput, measured on a noisy laptop and without the
  relay's own load ([stage-4-outbox-cost.md](../results/stage-4-outbox-cost.md)).
- One relay is a ceiling on throughput. If it becomes one, split the lock by key
  range.
- Order per account has one gap: if Kafka refuses an event for good after taking
  later ones from the same batch, consumers see those first and then again in
  order. A consumer that needs strict order must check `accountSeq`.
- Proven by `OutboxRelayIntegrationTest`, `LedgerEventsIntegrationTest` and
  `RelayCrashTest`, which kills the real process with `SIGKILL`. See
  [stage-4-local-run.md](../results/stage-4-local-run.md) and
  [stage-4-ci.md](../results/stage-4-ci.md).
