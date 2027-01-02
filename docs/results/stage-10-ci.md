# Stage 10 acceptance run: CI on `main`

The tests for busy accounts with several balances, on GitHub's machines and on the merged code.
Excerpts are copied from the run's logs, trimmed but not edited. This is a correctness run. The load
tests ran on a laptop, and are in the [local runs](stage-10-local-run.md).

## Run

- Run: https://github.com/shreyescodes/ledger-line/actions/runs/53254679246
- Commit: `cbe0935dddf9f2f0b4192de8917ddaeb6b94326c` (`main`, the merge of pull request 16)
- Started: 2027-01-02T05:32:46Z, finished: 2027-01-02T05:46:11Z (UTC)
- Result: **success**. 115 test classes, 1127 tests, 0 skipped, 0 failures, 0 errors

| Job | Result |
|---|---|
| Build and test | success |
| Dependency, secret and config scan | success |
| Local stack smoke test | success |
| Operations dashboard | success |
| Image scan (all five services and the dashboard) | success |
| Posting strategy benchmark | skipped |

## Busy accounts

Payments at the same time share the balances and add up, with each way of locking. A refund can spend
the money of all balances, and random sequences of holds and postings match a simple model.

```text
FeePartsIntegrationTest > capturingAPaymentWithAFeeUsesTheParts() PASSED
FeePartsIntegrationTest > concurrentPaymentsShareThePartsAndAddUp(PostingStrategyName) > [1] name = ORDERED_LOCKS PASSED
FeePartsIntegrationTest > concurrentPaymentsShareThePartsAndAddUp(PostingStrategyName) > [2] name = OPTIMISTIC PASSED
FeePartsIntegrationTest > concurrentPaymentsShareThePartsAndAddUp(PostingStrategyName) > [3] name = SERIALIZABLE PASSED
HoldPropertiesWithMerchantPartsIntegrationTest > anySequenceOfHoldsAndPostingsMatchesTheOracle() PASSED
LedgerPropertiesWithFeePartsIntegrationTest > anySequenceOfPostingsKeepsTheStoredBooksBalanced() PASSED
MerchantPartsIntegrationTest > aHoldForMoreThanAllPartsHaveIsRefusedAndMovesNothing() PASSED
MerchantPartsIntegrationTest > aRefundCanSpendTheMoneyOfAllParts() PASSED
MerchantPartsIntegrationTest > concurrentPaymentsShareThePartsAndAddUp(PostingStrategyName) > [1] name = ORDERED_LOCKS PASSED
MerchantPartsIntegrationTest > concurrentPaymentsShareThePartsAndAddUp(PostingStrategyName) > [2] name = OPTIMISTIC PASSED
MerchantPartsIntegrationTest > concurrentPaymentsShareThePartsAndAddUp(PostingStrategyName) > [3] name = SERIALIZABLE PASSED
MerchantPartsIntegrationTest > everythingAtOnce() PASSED
```

## Dashboard and smoke test

```text
Test Files  8 passed (8)
     Tests  85 passed (85)
2 passed (8.4s)
SMOKE TEST PASSED
```
