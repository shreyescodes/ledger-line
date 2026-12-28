# FiguresUnknown

**Ticket: on the next working day.** A service can't tell how much work is waiting, so its charts have gaps. **Other alerts depend on these numbers and stay silent:** OutboxStuck, PaymentsStuck, ConsumerStuck, ReconciliationBehind and more.

**Who notices:** nobody, but we're partly blind.

## Look

1. Which chart has a gap? Payments, outbox and breaks are read from the service's database, waiting events from Kafka.
2. The log of that service: [errors of a service](README.md#logs).

## What it can be, and what to do

| What you see | Likely cause | What to do |
|---|---|---|
| Numbers from the database | Postgres is down, slow or refuses the user for jobs (`*_jobs`), or something locks a table | [database-connections-used-up](database-connections-used-up.md) |
| Waiting events, and the outboxes get older | Kafka is down | [outbox-stuck](outbox-stuck.md) |

## It's over when

The charts have no gaps. Then look at them once: what did the silent alerts miss?
