# ADR-0019: Consumers use an inbox, retry topics and a dead-letter topic

- **Status:** Accepted
- **Date:** 2026-12-24
- **Stage:** 4

## Context

The outbox delivers at least once ([ADR-0017](0017-transactional-outbox-with-a-polling-relay.md)),
and Kafka itself repeats messages when a consumer dies before it commits its
offsets. So every consumer sees repeats. It also sees messages it can't handle,
and must neither lose them nor stand still because of them.

## Decision

1. **An `inbox` table with the key (consumer, event id).** The row is written in
   the same transaction as the event's effect, with `ON CONFLICT DO NOTHING`. If
   it is already there, nothing happens. Two deliveries at the same moment wait
   for each other on the key.
2. **What a failure means decides what happens:**

   | Failure | Reaction |
   |---|---|
   | The message is malformed, or its major version unknown | straight to the dead-letter topic; retrying can't help |
   | The database is down | wait and try the same message again, without limit; every other message would fail too |
   | Anything else | retry topics after 1, 5, 25 and 60 seconds, then the dead-letter topic |

3. **Retry topics instead of blocking**, so one stubborn message doesn't hold up
   its partition.
4. **Dead letters are kept, counted (`events_dead_total`) and logged without
   their content.** After a fix they can be sent to the main topic again; the
   inbox makes that safe.
5. **The inbox remembers 30 days.** That must be longer than any message can come
   back.
6. **`session.timeout.ms` is 15 seconds** instead of Kafka's 45. A killed
   consumer keeps its partitions for that long. The crash test showed events
   waiting more than a minute with the default after two kills.

## Alternatives considered

- **Kafka's exactly-once processing.** It covers reading from and writing to
  Kafka, not an insert in Postgres.
- **A unique key on the business table.** Enough for a plain insert, not for an
  update or for several effects, and every table would need its own trick. The
  `notification` table has none on purpose, so that the tests prove the inbox.
- **Check first, then insert.** Two deliveries at once would both pass the check.
- **Retry in place for every error.** Keeps the order, but one bad message stops
  its partition.

## Consequences

- **Retry topics break the order per account.** Notifications don't mind. A
  consumer that does must retry in place or check `accountSeq`.
- A shorter session timeout can throw out a slow but living consumer. That only
  causes repeats, which the inbox recognises.
- The inbox covers effects in its own database only. An HTTP call, such as a
  webhook to a merchant, needs a queue table here and an idempotency key at the
  receiver.
- A database outage stops the consumer. Watch the consumer lag, not only errors.
- When a connection dies in the middle of a transaction, the rollback fails too
  and hides the first error. `InboxConfiguration` lists both; a test that stops
  the database found this.
- Proven by `InboxIntegrationTest`, notification-service's
  `LedgerEventsIntegrationTest` and `RelayCrashTest`. See
  [stage-4-local-run.md](../results/stage-4-local-run.md) and
  [stage-4-ci.md](../results/stage-4-ci.md).
