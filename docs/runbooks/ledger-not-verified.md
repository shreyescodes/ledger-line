# LedgerNotVerified

**Ticket: on the next working day.** The invariants weren't checked for more than 10 minutes. Normally that happens every minute, and without it "0 violations" means nothing.

**Who notices:** nobody.

## Look

1. The log of ledger-service: [errors of a service](README.md#logs).
2. **one service** → ledger-service → *Database connections*.
3. What runs in the database: [slow queries and locks](README.md#database).

## What it can be, and what to do

| What you see | Likely cause | What to do |
|---|---|---|
| The log says that a statement was cancelled or a connection couldn't be had | The database is in trouble | [database-connections-used-up](database-connections-used-up.md) |
| The check itself has been running for minutes | The books have become too big for a full check | Check less often (`ledger.verifier.interval`), and plan a check that only looks at what is new |
| Nothing in the log | The job doesn't run: its threads are all busy | Keep a thread dump, then restart ledger-service |

## It's over when

*Books last verified* is below a minute.
