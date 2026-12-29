# LedgerInvariantViolated

**Page: act now.** The books are wrong. The verifier found rows that contradict an invariant of [DOMAIN.md §9](../../DOMAIN.md).

**Who notices:** nobody yet, and that's why it's urgent. Every posting makes it harder to find out what happened.

## Look

1. **ledger and books** → *Violations by check*: which one, and since when? More and more, or a single one?
2. The ledger's log says it too: [errors of a service](README.md#logs).
3. Ask for one tenant: `GET /v1/invariants`.
4. What changed at that time? A deployment, a migration, somebody with access to the database?

## What it can be, and what to do

| What you see | Likely cause | What to do |
|---|---|---|
| The number grows | Our code writes wrong entries | Stop ledger-service. Payments then wait and lose nothing. Roll back |
| One violation, after somebody worked in the database | A change by hand | Find it, and correct it with a transaction. Never change or delete entries |
| `balances_match_entries`, but the entries are right | A balance was changed without an entry | The entries are the truth. Correct the balance from them, with a second person looking on |

## It's over when

The next check, a minute later, finds 0. Write a postmortem in any case.
