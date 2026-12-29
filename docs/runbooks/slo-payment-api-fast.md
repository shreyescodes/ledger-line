# SLO payment-api-fast: answers are slow

**Page or ticket, depending on how fast.** More than 1% of the requests to payment-service take longer than 2.5 s. A request waits at most 2 s for its payment, so something else is slow.

**Who notices:** merchants. Their customers stand at the till.

## Look

1. **one service** → payment-service → *Slowest endpoints*. Also `GET`? Then it's not about payments.
2. **one service** → *Database connections* and *How long threads wait for a connection*.
3. **one service** → *Share of time spent on garbage collection* and *CPU*.
4. **payments** → *How long the ledger takes*.
5. **one service** → *Slow or failed requests, one by one*: open a few. Which step takes the time?

## What it can be, and what to do

| What you see | Likely cause | What to do |
|---|---|---|
| Threads wait for a connection | The pool is used up by slow queries or locks | [database-connections-used-up](database-connections-used-up.md) |
| The ledger is slow | The same questions, one service further | **one service** → ledger-service. Many *Postings tried again*: one account gets very many postings |
| Garbage collection takes more than 10%, the heap doesn't shrink | Memory leak or too little memory | Restart that instance, which helps for a while. To find the leak, start it with `JAVA_TOOL_OPTIONS=-XX:+HeapDumpOnOutOfMemoryError` |
| CPU at the limit and many requests | Too much traffic | More instances. Rate limits (ADR-0032) already hold back single tenants |

## It's over when

99% of the requests are faster than 2.5 s again, and the budget no longer shrinks faster than 1.
