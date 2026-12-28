# WebhooksDead

**Ticket: on the next working day.** A webhook was given up. The merchant's server didn't accept it in ten attempts over three days.

**Who notices:** a merchant, who doesn't know about a payment.

## Look

1. **events and webhooks** → *Webhook attempts per minute, by the merchant's answer*: one merchant, or do all refuse?
2. Which ones: [webhooks that were given up](README.md#database). `last_answer` says what the server said.

## What it can be, and what to do

| What you see | Likely cause | What to do |
|---|---|---|
| One endpoint | The merchant's server is gone, or its address is wrong | Tell the merchant. They can send webhooks again themselves with `POST /v1/webhook-endpoints/{id}/deliveries/{id}/send-again` |
| Many endpoints, "no answer" | We don't get out: network, DNS or a proxy | Fix it, then send them again |
| Many endpoints refuse with 401 or 400 | Our signature is wrong, for example after `WEBHOOK_KEY` was changed | Set the old key again. All secrets are derived from it |

## It's over when

The alert ends an hour after the last one. The merchant can also look payments up with `GET /v1/payments/{id}`.
