# PspNotAnswering

**Ticket: on the next working day.** Too many calls to the PSP failed or were slow, so the circuit breaker holds calls back. New payments wait and are sent when it lets them through.

**Who notices:** customers, whose payments take longer. If it's bad enough, `payments-settled` or `PaymentsStuck` page.

## Look

1. **payments** → *Circuit breakers*: payments (`psp-submit`), status checks (`psp-status`), or both?
2. **payments** → *Payments sent to the PSP, per second* and *How long the PSP takes*: errors, or slow?
3. **overview** → *Calls that fail*: only to the PSP, or do calls to everyone fail? Then it's our network.

## What it can be, and what to do

| What you see | Likely cause | What to do |
|---|---|---|
| Calls fail at once | The PSP is down | Call the PSP and look at its status page. Nothing else to do: payments wait for up to 24 hours, then we give them up and free the money |
| Calls take 3 s, then fail | The PSP is overloaded, or the network loses packets | The same |
| Only `psp-status` | The PSP takes payments, but doesn't say what became of them | Webhooks still settle most of them |
| Since a deployment of ours | We send something wrong, or a key has expired | Roll back |

## It's over when

The breakers are closed. The payments that waited go out by themselves; watch *Unfinished payments* go down. In the local stack, mock-psp misbehaves only if told to: `curl localhost:8083/control/behaviour`.
