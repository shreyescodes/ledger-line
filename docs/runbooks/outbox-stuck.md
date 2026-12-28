# OutboxStuck

**Page: act now.** An event has been in a service's outbox for more than 2 minutes instead of a fraction of a second.

**Who notices:** merchants, whose webhooks don't come. Payments and postings go on, and no event gets lost.

## Look

1. **events and webhooks** → *Age of the oldest event in the outbox*: one service, or both?
2. **events and webhooks** → *Events waiting for a consumer*: a gap means that Kafka doesn't answer notification-service either.
3. The log: "Events are waiting in the outbox" comes with a reason. [Errors of a service](README.md#logs).

## What it can be, and what to do

| What you see | Likely cause | What to do |
|---|---|---|
| Both services | Kafka is down or full | `docker compose -f infra/compose/compose.yaml ps kafka`, then its log. Bring it back; the relays go on by themselves |
| One service; the log says that a message is too large or a topic is missing | The first event can't be sent, and those behind it wait, to stay in order | Fix the reason: the topic, or its limits. Don't delete the event: a consumer would never hear of it |
| One service, nothing in the log | No instance has the relay's lock, or the one that has it hangs | [Slow queries and locks](README.md#database), then restart the service |

## It's over when

The age is below a second, and *Events published per second* shows the ones that waited.
