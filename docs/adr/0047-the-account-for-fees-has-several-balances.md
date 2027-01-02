# ADR-0047: The account for fees can have several balances

- **Status:** Accepted. Built, and off by default
- **Date:** 2027-01-02
- **Stage:** 10

## Context

A payment with a fee has three entries: the payer, the merchant, and the tenant's one `FEE_REVENUE`
account. Each posting locks the balance rows it changes until it commits. So all payments of a tenant with a
fee wait for each other, whoever pays whom. In the
[load test](../results/stage-10-local-run.md#the-queue-for-credits-compared-in-turns) 64 merchants who share
this account got about half as much through as 64 merchants without a fee, and as little as one single merchant.

A queue in front of the database didn't help ([ADR-0044](0044-queue-contending-credits-before-the-database.md)).
The row itself has to be split.

## Decision

The account for fees can have up to 16 **parts**. Each part is a row in `account` like any other, with its own
balance, its own numbered entries and its own statement. The first part is the account the tenant always had.

- **Callers notice nothing.** They name the account as before. The ledger draws one part at random for each
  posting and writes the entry there.
- **The rules in the database stay as they are.** A part is an account, so locks, sequence numbers, append-only
  entries and every check of the invariants apply to it unchanged.
- **`GET /v1/accounts/{id}`** of the first part gives the balance of all parts together, and lists them in
  `parts`. A statement belongs to one part, because only within a part do entries have an order without gaps.
- **Only `FEE_REVENUE`.** Nothing waits for its balance: it has no lower limit, and doesn't have to return to zero.
- **A hold stays where it is.** Its money is reserved on one balance, so the capture takes it from there.
- **`ledger.posting.fee-parts`** sets how many. It is 1, which is how it was before, because the
  comparison below didn't settle whether payments get faster.

The ledger draws the part, and not payment-service. A payment whose answer was lost is sent again with the same
idempotency key, and the ledger refuses a key that comes back with a different request. If the caller chose
the part, changing their number while payments are under way would make such payments fail.

## Alternatives considered

- **Several balance rows for one account,** without accounts of their own. Then the numbering of entries,
  statements, and most checks of the invariants would need a second dimension.
- **Collect fees later in one posting.** The books would be incomplete in between, and a payment and its
  fee would no longer be one transaction.
- **Lock the account for fees last,** to hold the lock for a shorter time. All payments would still go
  through one row, one after the other. Not tried.
- **Split `PSP_CLEARING` too.** Every top-up and payout writes to it, so it has the same problem. But
  its balance must return to zero after each settlement, and reconciliation posts to it by name. That is a
  decision of its own, if a measurement calls for it.

## What we measured

We compared [one balance against eight](../results/stage-10-local-run.md#the-second-time-on-battery-throughout)
twice, in four turns each. With eight, about 3 of the ledger's 10 database connections waited for a locked row
instead of 7 or 8, in every run. That is what the parts are for.

The median throughput rose from 220 to 641 postings a second in the second comparison. But one run with eight was
slower than the best run with one, so by our rule the gain isn't clear. Payments through payment-service, which
all have a fee, got no faster that we can see. So the default stays at 1, and a tenant with many fees is a
reason to try more.

## Consequences

- Whoever adds up fees must add up all accounts of the type. Our own code already does.
- A tenant gets its parts when somebody asks for its account for fees, which payment-service does once after
  each start. Until then the first part does the work alone, which is slower but correct.
- The number can go up and down at any time, and a change takes effect with that request. Parts that are no
  longer drawn keep their balance.
- `V13` replaces the unique index that the previous version names when it opens an account. While both versions
  run side by side, the previous one can't open accounts. We deploy nowhere yet; from Stage 11 on, such a
  change needs two releases.
- One busy merchant is still one row. Merchants spend their balance, so parts need a rule for that:
  [ADR-0048](0048-a-busy-merchant-can-have-several-balances.md).

Tests: `FeePartsIntegrationTest`, and the suites for random postings and for retries, which run with one part
and with four.
