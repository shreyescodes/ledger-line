# ConsumerStuck

**Page: act now.** Events have been waiting in Kafka for 5 minutes, and the consumer handled none.

**Who notices:** merchants, whose webhooks don't come, and customers, who hear nothing.

## Look

1. **events and webhooks** → *Events waiting for a consumer*: one consumer, or both?
2. **one service** → notification-service → *Database connections* and *Warnings and errors logged*.
3. Who has which partition: [consumer groups](README.md#kafka). `CONSUMER-ID` is empty if nobody does.

## What it can be, and what to do

| What you see | Likely cause | What to do |
|---|---|---|
| Both consumers, and requests fail too | notification-service can't reach its database | [database-connections-used-up](database-connections-used-up.md) |
| Nobody has the partitions | The consumers have left the group or can't join it | The log says why. Restart notification-service |
| Somebody has them, but `CURRENT-OFFSET` stands still | A thread hangs, for example at a lock | [Slow queries and locks](README.md#database). Keep a thread dump, then restart |
| Only one partition stands still | The event at its front hangs, but doesn't fail | The same. If it hangs again, look at that event |

## It's over when

The number of waiting events falls. A restart is safe: the inbox recognises events that come again.
