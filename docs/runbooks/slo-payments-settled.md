# SLO payments-settled: payments take too long or are given up

**Page or ticket, depending on how fast.** More than 1% of the payments that finished took longer than a minute, or were given up because of the PSP.

**Who notices:** customers. Their money is reserved, but nobody has been paid.

## Look

1. **payments** → *Unfinished payments, waiting …* says for what.
2. **payments** → *Circuit breakers*, *Payments sent to the PSP, per second* and *How long the PSP takes*.
3. **payments** → *How long the ledger takes*.

## What it can be, and what to do

| What you see | Likely cause | What to do |
|---|---|---|
| They wait to be sent, a breaker is open | The PSP is down or slow | [psp-not-answering](psp-not-answering.md) |
| Many in doubt, calls to the PSP fail, breakers closed | The PSP loses some answers. We ask until we know | Nothing by hand. If it doesn't stop, tell the PSP |
| They wait for the ledger | The ledger is down or slow | [service-down](service-down.md), or **one service** → ledger-service |
| Nothing waits any more | It's over: these are the payments that have finished since | Watch *From the request to the result* |

## It's over when

Nothing waits in **payments**, and new payments finish within seconds. The alert itself can stay on for up to an hour, until the late ones are out of its window.
