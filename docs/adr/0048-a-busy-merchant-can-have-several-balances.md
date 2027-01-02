# ADR-0048: A busy merchant can have several balances

- **Status:** Accepted. Built, and no merchant has it until somebody asks
- **Date:** 2027-01-02
- **Stage:** 10

## Context

All payments to one merchant change the same balance row, and each holds its lock until it commits. So they go
through one after the other. For the account for fees we solved this with parts
([ADR-0047](0047-the-account-for-fees-has-several-balances.md)): several balances that count as one account.

A merchant differs in one way. Nobody spends the fees, but a merchant pays refunds and is paid out, and that
needs enough money. If a merchant has 400 rupees spread over four balances, a refund of 300 must still work.

## Decision

A merchant's account can have up to 16 parts as well. `PUT /v1/accounts/{id}/parts` with `{"parts": 8}` turns it
on for one merchant, and `{"parts": 1}` turns it off again.

- **Payments** go to one part, drawn at random, like fees.
- **Refunds and payouts start with a hold,** and a hold is on one balance. So the ledger locks all parts, adds
  them up, and refuses if that isn't enough. If the account's own balance is too small, it first collects what
  the other parts have. Collecting and placing the hold are one database transaction.
- **Collecting is a transaction of its own type,** `CONSOLIDATION`, with entries on both sides like any other. It
  moves nothing in or out of the account. Only the ledger itself can post one.
- **Chargebacks** hit a random part, and may take it below zero. The sum of all parts counts.
- **Events name the whole account** in a new optional field `partOf`. notification-service tells the merchant
  about its account, not about a part, and says nothing about a `CONSOLIDATION`.
- **Only on request,** because nearly all merchants are not busy. Eight balances each would only make refunds
  slower for them.

The number of parts is now stored with the account, for fees too. A posting draws a random number, and its
remainder picks the part, so one query serves accounts with any number of parts.

## Alternatives considered

- **Parts for every merchant.** One setting instead of a request per merchant, but more rows, and more work for
  each refund.
- **Let a hold cover several balances.** Then capturing, voiding and expiring a hold would have to deal with
  several rows, for every account. Collecting keeps all of that as it was.
- **Several payments in one database transaction.** One lock and one commit would serve many payments, without
  extra balances. But they would lock their payers in no fixed order, which allows deadlocks
  ([ADR-0014](0014-ordered-row-locks-prevent-overdrafts.md)), and one slow request would hold up the others.
- **A queue in front of the database.** Tried, and it didn't help
  ([ADR-0044](0044-queue-contending-credits-before-the-database.md)).

## What we measured

We compared [one balance against eight](../results/stage-10-local-run.md#the-second-time-on-battery-throughout)
twice, in four turns each. Straight to the ledger, a merchant with eight took 722 postings a second instead of
288 at the median of the second comparison, and every run with eight beat every run with one. In the first one
the runs overlapped. In both, about 3 of the ledger's 10 database connections waited for a locked row, not 7.

Payments through payment-service gained nothing that we can see. On our laptop something else limits them before
the merchant's row does.

So nobody should turn this on just in case. It is for a merchant whose payments are seen waiting for its row.

## Consequences

- **Each part has its own statement.** `GET /v1/accounts/{id}` gives the sum and lists the parts, but there is no
  single statement with numbers that have no gaps. That is the price of entries that don't wait for each other.
- While a refund or payout is being prepared, payments to that merchant wait for a moment, because it locks all parts.
- Turning it off leaves the money where it is. The next hold that needs it collects it.
- `PSP_CLEARING` is still one row, and every payment from or to outside writes to it.

Tests: `MerchantPartsIntegrationTest`, and the random scenarios for holds, which run with and without parts
against the same model.
