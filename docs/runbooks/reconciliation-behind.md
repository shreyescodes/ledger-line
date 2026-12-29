# ReconciliationBehind

**Ticket: on the next working day.** There is a tenant whose books weren't compared with the PSP's file for a day that is long over. The file is there at 06:00 UTC on the next day, and we look every 10 minutes.

**Who notices:** nobody today. But differences stay hidden, and payments without an outcome stay open.

## Look

1. Which tenant and day, and why: [days that aren't reconciled](README.md#database).
2. The log of reconciliation-service: [errors of a service](README.md#logs).

## What it can be, and what to do

| What you see | Likely cause | What to do |
|---|---|---|
| The day `FAILED` | The column `failure` says why: the PSP, the ledger or payment-service didn't answer, or the file is broken | If a service was down, the next run goes on by itself. If the file is broken, ask the PSP for a new one |
| There is no row for the day | The PSP has no file for this tenant | Ask the PSP |
| Local stack, an old tenant | mock-psp forgets its payments when it restarts, so that file never comes | Nothing is wrong. `make clean` starts over with an empty database |
| Many days | Nobody looked for a while, or the service was off | Leave it running: every run catches up on all missing days |

## It's over when

*Reconciled up to … ago* is below 30 hours. To try a day at once: `PUT /v1/reconciliations/{date}`.
