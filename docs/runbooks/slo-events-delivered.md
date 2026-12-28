# SLO events-delivered: events arrive late

**Page or ticket, depending on how fast.** More than 1% of the events took longer than 10 s to have their effect in notification-service, or nobody could handle them.

**Who notices:** merchants, whose webhooks come late. Payments themselves aren't affected.

## Look

1. **events and webhooks**, from the top: does it wait in the outbox, in Kafka, or is it given up?

## What it can be, and what to do

| What you see | Likely cause | What to do |
|---|---|---|
| The outbox gets older | Kafka is down, or the relay doesn't run | [outbox-stuck](outbox-stuck.md) |
| Events wait for a consumer, none is handled | notification-service is stuck | [consumer-stuck](consumer-stuck.md) |
| Events wait, and many are handled | It catches up, after an outage or with too much traffic | Wait. If the queue still grows, add an instance (up to 6, one per partition) |
| Events are given up | A bug, or an event that we don't understand | [events-dead](events-dead.md) |

## It's over when

No events wait, and *From the fact to its effect* is below a second.
