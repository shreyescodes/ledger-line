# ReconciliationBreaksOld

**Ticket: on the next working day.** Nobody has resolved a difference between the PSP's file and our books for three days.

**Who notices:** depends on the difference. Its amount sits in SUSPENSE, where it belongs to nobody.

## Look

1. **ledger and books** → *Open breaks by reason* and *Age of the oldest break*.
2. The breaks: `GET /v1/breaks?status=OPEN&reason=...` at reconciliation-service, and `GET /v1/breaks/{id}` for both sides and the history.

## What it can be, and what to do

| What you see | Likely cause | What to do |
|---|---|---|
| `TIMING_DIFF` | The other side should have come within two days. It didn't | Treat it like the two below |
| `MISSING_IN_LEDGER` | The PSP moved money that we know nothing about | Ask the PSP what it was. `MOVE` it to where it belongs |
| `MISSING_IN_PSP` | We have a payment that the PSP doesn't settle | Ask the PSP. If it never happened, `MOVE` the amount back to the payer |
| `AMOUNT_MISMATCH`, `CURRENCY_MISMATCH`, `DUPLICATE_IN_PSP` | A mistake of the PSP, usually | Ask for a correction. It comes in a later file, as a break with the same amount the other way round: `OFFSET` the two |

## It's over when

The break is resolved with `PUT /v1/breaks/{id}/resolution`. The README has the [actions](../../README.md#reconciliation-api-reconciliation-service-port-8084).
