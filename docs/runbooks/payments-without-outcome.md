# PaymentsWithoutOutcome

**Ticket: on the next working day.** We asked the PSP for half an hour what became of a payment, and don't know. Now we've stopped asking. The money stays reserved.

**Who notices:** the customer.

## Look

1. Which ones: `GET /v1/payments/unresolved` at payment-service, or [unfinished payments](README.md#database), state `PSP_UNKNOWN`.
2. **payments** → *Payments sent to the PSP, per second*: does the PSP answer now?

## What it can be, and what to do

| What you see | Likely cause | What to do |
|---|---|---|
| It's from today | The PSP's settlement file will tell. It comes at 06:00 UTC on the next day, and settles the payment by itself ([ADR-0027](../adr/0027-settlement-files-settle-unknown-payments.md)) | Wait for it |
| The file came and the payment is still open | The file doesn't have it, so the PSP probably never executed it | Ask the PSP. They can also send their webhook again, which settles it |
| Many at once | The PSP had an outage | Tell the PSP; the rest as above |

## It's over when

*Need a person* is 0.
