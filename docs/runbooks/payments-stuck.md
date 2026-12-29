# PaymentsStuck

**Page: act now.** A payment hasn't finished for more than 15 minutes. The alert says in which state.

**Who notices:** a customer whose money is reserved, and a merchant who waits for it.

## Look

1. **payments** → *Age of the oldest, waiting …* and *Unfinished payments*: one, or many?
2. Which ones: [unfinished payments](README.md#database).
3. The whole story of one: **payments** → *What happened to this payment*, [its history](README.md#database) and [its log lines](README.md#logs).

## What it can be, and what to do

| What you see | Likely cause | What to do |
|---|---|---|
| `PENDING_PSP`, a breaker is open | The PSP is down. We hold the payment back for up to 24 hours, then we give it up and free the money | [psp-not-answering](psp-not-answering.md) |
| `PSP_UNKNOWN` | The PSP doesn't say what became of it. After 30 minutes we stop asking | [payments-without-outcome](payments-without-outcome.md) |
| `INITIATED`, `FUNDS_HELD`, `PSP_CONFIRMED`, `POSTED` or `COMPENSATING` | They wait for the ledger | Is it up? Do calls to it fail (**overview** → *Calls that fail*)? |
| One single payment, with an incident | The ledger refused something that it shouldn't | [payment-incident-open](payment-incident-open.md) |
| Many, `next_attempt_at` lies in the past, and nothing else is wrong | The workers of payment-service hang | Keep a thread dump, then restart it. That's safe, see [service-down](service-down.md) |

## It's over when

*Age of the oldest* is back to seconds. **Never change the state of a payment by hand:** the money in the ledger and at the PSP wouldn't follow.
