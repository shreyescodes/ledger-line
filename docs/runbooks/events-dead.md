# EventsDead

**Ticket: on the next working day.** An event failed five times within a minute and a half, and is now in the dead-letter topic.

**Who notices:** one customer or merchant, who didn't hear about a payment.

## Look

1. What it is, and why it failed: [dead letters](README.md#kafka). The headers have the exception.
2. How many, when, and by which consumer: **events and webhooks** → *Events given up per minute*. The alert stays for an hour, so look for new ones.

## What it can be, and what to do

| What you see | Likely cause | What to do |
|---|---|---|
| All of one type, since a deployment | notification-service doesn't understand them | Fix it, deploy, then send them again |
| Different ones, all at one time | The database or something else was down for longer than the retries | Send them again |
| Not an event at all | Somebody wrote to the topic by hand | Leave it there |

## It's over when

They were [sent again](README.md#kafka) and nothing new arrives in the dead-letter topic. Sending again is safe: the inbox ignores what was already done. The alert ends an hour after the last one.
