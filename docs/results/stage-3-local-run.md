# Stage 3 acceptance run: local

Evidence for the Stage 3 criterion "retrying a request 50x concurrently yields
exactly one effect", plus the hold races and property tests. Excerpts are copied
from the raw Gradle log and JUnit reports, trimmed but not edited. This is a
correctness run, not a performance measurement.

## Run

- Commit: `31671c81964fcb808c8ee0d598544e422a7827f4` (`stage-3-idempotency-holds`). Its message was reworded after the
  run, when its hash was `8794cf3`; the files are identical.
- Command: `./gradlew :libs:common:test :services:ledger-service:test --rerun-tasks`
- Started: 2026-12-24T07:47:12Z, finished: 2026-12-24T07:47:55Z (UTC)
- Result: **BUILD SUCCESSFUL in 42s**
- 18 test classes, 103 tests, 0 skipped, 0 failures, 0 errors

## Environment

```text
Apple M5, 10 cores, 16 GiB; macOS 27.3.1
Docker 29.10.1 (arm64): 10 CPUs, 7.7 GiB
Java: Temurin 25.0.5+8; Spring Boot 4.1.4
Database: jdbc:postgresql://localhost:49787/test?loggerLevel=OFF (PostgreSQL 18.6)
Successfully applied 6 migrations to schema "public", now at version v6
Connection pool: 10 (the default)
```

## Acceptance: 50 concurrent retries, one effect

`IdempotentApiIntegrationTest` sends one HTTP request 50 times at once with the
same key. It asserts that one request did the work, that all 50 responses have
the same status, `Location` and body, and that the database holds one effect.

```text
IDEMPOTENCY HTTP open account: 50 concurrent retries, 1 executed, 49 replayed, 1 distinct responses, status 201
IDEMPOTENCY HTTP post transaction: 50 concurrent retries, 1 executed, 49 replayed, 1 distinct responses, status 201
IDEMPOTENCY HTTP refused transfer: 50 concurrent retries, 1 executed, 49 replayed, 1 distinct responses, status 422
IDEMPOTENCY HTTP authorize hold: 50 concurrent retries, 1 executed, 49 replayed, 1 distinct responses, status 201
IDEMPOTENCY HTTP capture hold: 50 concurrent retries, 1 executed, 49 replayed, 1 distinct responses, status 201
IDEMPOTENCY HTTP void hold: 50 concurrent retries, 1 executed, 49 replayed, 1 distinct responses, status 200
IDEMPOTENCY HTTP transfer: 50 concurrent retries, 1 executed, 49 replayed, 1 distinct responses, status 201
```

`IdempotencyIntegrationTest` does the same below HTTP with each posting strategy.

```text
IDEMPOTENCY ORDERED_LOCKS: 50 concurrent retries, 1 executed, 49 replayed, 1 distinct responses
IDEMPOTENCY OPTIMISTIC: 50 concurrent retries, 1 executed, 49 replayed, 1 distinct responses
IDEMPOTENCY SERIALIZABLE: 50 concurrent retries, 1 executed, 49 replayed, 1 distinct responses
```

## Holds under concurrency

600 operations on 24 threads across five wallets: authorize, capture, void and
direct transfers, aimed at the same accounts and the same holds. After each
strategy the test asserts zero invariant violations, no wallet with a negative
available balance, and that no money appeared or vanished.

```text
HOLDS ORDERED_LOCKS: 600 concurrent operations: {DONE=170, REFUSED=224, ALREADY_RESOLVED=206}
HOLDS OPTIMISTIC: 600 concurrent operations: {DONE=159, REFUSED=235, ALREADY_RESOLVED=206}
HOLDS SERIALIZABLE: 600 concurrent operations: {DONE=162, REFUSED=232, ALREADY_RESOLVED=195, GAVE_UP=11}
```

The Stage 2 criterion still holds with the new balance rule:

```text
CONCURRENCY ORDERED_LOCKS: 1000 transfers, 906 posted, 94 rejected (insufficient funds), 0 gave up, 0 retries
CONCURRENCY OPTIMISTIC: 1000 transfers, 860 posted, 117 rejected (insufficient funds), 23 gave up, 1941 retries
CONCURRENCY SERIALIZABLE: 1000 transfers, 845 posted, 145 rejected (insufficient funds), 10 gave up, 1598 retries
```

## Do the tests notice bugs?

Each bug below was put into a throwaway copy of the code on purpose, and the
named tests were run against it.

| Deliberate bug | Caught by |
|---|---|
| the optimistic update ignores `held` | `HoldsIntegrationTest` (mixed operations, OPTIMISTIC) |
| the overdraft rule checks the ledger balance instead of available | `HoldTest`, `HoldPropertiesIntegrationTest` |
| the hold's row isn't locked before it is resolved | `HoldsIntegrationTest` (racing resolutions and mixed operations) |
| no savepoint around the work | `IdempotencyIntegrationTest` (a refusal undoes earlier writes) |
| the key commits in its own transaction | `IdempotencyIntegrationTest` (crash, stuck original, 50 retries under every strategy) |

## Local stack smoke test

`make smoke` against the full Compose stack, with images built from this branch.
Postgres was published on another host port, because a local Postgres already
used 5432.

```text
ok    postgres has one database per service: ledger,notification,payment,postgres,reconciliation,template0,template1
ok    kafka broker answers
ok    redis answers PONG
ok    ledger-service ready: {"components":{"db":{"status":"UP"},"readinessState":{"status":"UP"}},"status":"UP"}
ok    payment-service ready: {"components":{"db":{"status":"UP"},"readinessState":{"status":"UP"}},"status":"UP"}
ok    mock-psp ready: {"components":{"readinessState":{"status":"UP"}},"status":"UP"}
ok    reconciliation-service ready: {"components":{"readinessState":{"status":"UP"}},"status":"UP"}
ok    notification-service ready: {"components":{"readinessState":{"status":"UP"}},"status":"UP"}
ok    ledger-service replays a retried write: 2 requests, 1 account
ok    prometheus scrapes all 5 services
ok    grafana reaches prometheus
ok    keycloak serves the ledgerline realm
SMOKE TEST PASSED
```

## Every test result

The architecture rules also passed; they are left out here.

```text
TimeOrderedIdGeneratorTest > makesVersion7IdsStampedWithTheInjectedClock() PASSED
TimeOrderedIdGeneratorTest > idsFromTheSameMillisecondStillSortInCreationOrder() PASSED
IdempotencyKeyTest > quotedAndBareHeadersAreTheSameKey() PASSED
IdempotencyKeyTest > refusesEmptyOverlongAndUnprintableKeys() PASSED
RequestFingerprintTest > theSameRequestHasTheSameFingerprint() PASSED
RequestFingerprintTest > onlyAcceptsSha256Bytes() PASSED
RequestFingerprintTest > anyDifferenceChangesIt() PASSED
BasisPointsTest > roundsHalfUpExactlyOnce() PASSED
BasisPointsTest > theWorkedExampleFromDomainMd() PASSED
BasisPointsTest > refusesNegativeAmountsAndImpossibleRates() PASSED
BasisPointsTest > feePlusNetIsAlwaysTheWholeAmount() PASSED
MoneyTest > addsAndSubtractsWithinOneCurrency() PASSED
MoneyTest > currencyCodesMustBeRealIso4217Codes() PASSED
MoneyTest > overflowFailsInsteadOfWrappingAround() PASSED
MoneyTest > formatsWithTheCurrencysOwnNumberOfDecimals() PASSED
MoneyTest > refusesCrossCurrencyArithmetic() PASSED
ConcurrentTransfersIntegrationTest > thousandParallelTransfersAcrossTenAccountsKeepEveryInvariant(PostingStrategyName) > ORDERED_LOCKS PASSED
ConcurrentTransfersIntegrationTest > thousandParallelTransfersAcrossTenAccountsKeepEveryInvariant(PostingStrategyName) > OPTIMISTIC PASSED
ConcurrentTransfersIntegrationTest > thousandParallelTransfersAcrossTenAccountsKeepEveryInvariant(PostingStrategyName) > SERIALIZABLE PASSED
HoldPropertiesIntegrationTest > anySequenceOfHoldsAndPostingsMatchesTheOracle() PASSED
HoldTest > aHoldWithoutAnExpiryNeverExpires() PASSED
HoldTest > aPostingCanNotSpendHeldMoney() PASSED
HoldTest > aHoldIsResolvedExactlyOnce() PASSED
HoldTest > aCaptureTakesAtMostTheHoldAndReleasesTheRest() PASSED
HoldTest > reservingNeedsAvailableMoneyOnEveryAccountType() PASSED
HoldTest > holdsNeedAPositiveAmountAndAFutureExpiry() PASSED
HoldsIntegrationTest > oneBrokenHoldDoesNotBlockTheExpiryOfTheOthers() PASSED
HoldsIntegrationTest > concurrentHoldsNeverReserveMoreThanThereIs(PostingStrategyName) > ORDERED_LOCKS PASSED
HoldsIntegrationTest > concurrentHoldsNeverReserveMoreThanThereIs(PostingStrategyName) > OPTIMISTIC PASSED
HoldsIntegrationTest > concurrentHoldsNeverReserveMoreThanThereIs(PostingStrategyName) > SERIALIZABLE PASSED
HoldsIntegrationTest > heldMoneyCanNotBeSpentUntilTheHoldIsVoided(PostingStrategyName) > ORDERED_LOCKS PASSED
HoldsIntegrationTest > heldMoneyCanNotBeSpentUntilTheHoldIsVoided(PostingStrategyName) > OPTIMISTIC PASSED
HoldsIntegrationTest > heldMoneyCanNotBeSpentUntilTheHoldIsVoided(PostingStrategyName) > SERIALIZABLE PASSED
HoldsIntegrationTest > aMixOfHoldsAndTransfersKeepsEveryInvariant(PostingStrategyName) > ORDERED_LOCKS PASSED
HoldsIntegrationTest > aMixOfHoldsAndTransfersKeepsEveryInvariant(PostingStrategyName) > OPTIMISTIC PASSED
HoldsIntegrationTest > aMixOfHoldsAndTransfersKeepsEveryInvariant(PostingStrategyName) > SERIALIZABLE PASSED
HoldsIntegrationTest > aPartialCaptureReleasesTheRest(PostingStrategyName) > ORDERED_LOCKS PASSED
HoldsIntegrationTest > aPartialCaptureReleasesTheRest(PostingStrategyName) > OPTIMISTIC PASSED
HoldsIntegrationTest > aPartialCaptureReleasesTheRest(PostingStrategyName) > SERIALIZABLE PASSED
HoldsIntegrationTest > onlyHoldsWithAnExpiryThatHasPassedExpire() PASSED
HoldsIntegrationTest > aRefusedCaptureLeavesTheHoldAlone() PASSED
HoldsIntegrationTest > racingResolutionsHaveExactlyOneWinner(PostingStrategyName) > ORDERED_LOCKS PASSED
HoldsIntegrationTest > racingResolutionsHaveExactlyOneWinner(PostingStrategyName) > OPTIMISTIC PASSED
HoldsIntegrationTest > racingResolutionsHaveExactlyOneWinner(PostingStrategyName) > SERIALIZABLE PASSED
IdempotencyIntegrationTest > aRefusalIsRememberedEvenIfTheRetryWouldSucceed() PASSED
IdempotencyIntegrationTest > fiftyConcurrentRetriesHaveExactlyOneEffect(PostingStrategyName) > ORDERED_LOCKS PASSED
IdempotencyIntegrationTest > fiftyConcurrentRetriesHaveExactlyOneEffect(PostingStrategyName) > OPTIMISTIC PASSED
IdempotencyIntegrationTest > fiftyConcurrentRetriesHaveExactlyOneEffect(PostingStrategyName) > SERIALIZABLE PASSED
IdempotencyIntegrationTest > aKeyReusedForSomethingElseIsRefusedAndChangesNothing() PASSED
IdempotencyIntegrationTest > aRefusalUndoesWhatTheWorkAlreadyWrote() PASSED
IdempotencyIntegrationTest > aStrategyRefusesToJoinAnotherIsolationLevel() PASSED
IdempotencyIntegrationTest > keysBelongToOneTenant() PASSED
IdempotencyIntegrationTest > aCrashBeforeTheCommitLeavesNothingAndTheRetryDoesTheWork() PASSED
IdempotencyIntegrationTest > aDuplicateGivesUpWaitingWhenTheOriginalTakesTooLong() PASSED
IdempotencyIntegrationTest > keysAreForgottenOnlyAfterTheirTimeToLive() PASSED
IdempotentApiIntegrationTest > fiftyConcurrentAccountOpeningsWithOneKeyOpenOneAccount() PASSED
IdempotentApiIntegrationTest > fiftyConcurrentPostingsWithOneKeyPostOnce() PASSED
IdempotentApiIntegrationTest > aKeyReusedForAnotherPayloadOrPathIs422() PASSED
IdempotentApiIntegrationTest > aDuplicateOfAStuckRequestGets409AndCanRetryLater() PASSED
IdempotentApiIntegrationTest > aRefusalIsReplayedToo() PASSED
IdempotentApiIntegrationTest > theSamePayloadWrittenDifferentlyIsStillARetry() PASSED
IdempotentApiIntegrationTest > aWholeHoldLifecycleWithEveryStepRetriedFiftyTimes() PASSED
IdempotentApiIntegrationTest > fiftyConcurrentTransfersWithOneKeyMoveTheMoneyOnce() PASSED
IdempotentApiIntegrationTest > aWriteWithoutAUsableKeyIs400() PASSED
LedgerApiIntegrationTest > anOverdraftIsRefusedAndChangesNothing() PASSED
LedgerApiIntegrationTest > statementsPageThroughEveryEntryExactlyOnce() PASSED
LedgerApiIntegrationTest > badRequestsAreRejectedBeforeTheLedger() PASSED
LedgerApiIntegrationTest > openAccountReturnsItWithAZeroBalance() PASSED
LedgerApiIntegrationTest > transferMovesMoneyAndShowsUpOnBothStatements() PASSED
LedgerApiIntegrationTest > anUnbalancedTransactionIsRefused() PASSED
LedgerApiIntegrationTest > theInvariantEndpointReportsHealthyBooks() PASSED
LedgerApiIntegrationTest > aHoldReservesMoneyUntilItIsCaptured() PASSED
LedgerApiIntegrationTest > anotherTenantCanNotSeeOrUseTheseAccounts() PASSED
LedgerPropertiesIntegrationTest > anySequenceOfPostingsKeepsTheStoredBooksBalanced() PASSED
LedgerSchemaIntegrationTest > theDatabaseItselfResolvesAHoldOnlyOnce() PASSED
LedgerSchemaIntegrationTest > anUnbalancedTransactionIsRefusedAtCommit() PASSED
LedgerSchemaIntegrationTest > theAppRoleCanNotUpdateOrDeleteEntries() PASSED
LedgerSchemaIntegrationTest > theDatabaseItselfKeepsHeldMoneyFromBeingSpent() PASSED
LedgerSchemaIntegrationTest > theAppRoleCanNotChangeAnAccountsFlags() PASSED
LedgerSchemaIntegrationTest > theAppRoleCanStillPostThroughTheLedger() PASSED
LedgerSchemaIntegrationTest > anEntryMustBeInItsAccountsCurrency() PASSED
LedgerSchemaIntegrationTest > evenTheOwnerCanNotRewriteHistory() PASSED
LedgerSchemaIntegrationTest > aTransactionNeedsAtLeastTwoEntries() PASSED
LedgerSchemaIntegrationTest > theDatabaseItselfRefusesAnOverdraft() PASSED
LedgerServiceIntegrationTest > livenessIsUp() PASSED
LedgerServiceIntegrationTest > prometheusMetricsAreTaggedWithTheApplicationName() PASSED
LedgerServiceIntegrationTest > readinessIsUpWithItsComponents() PASSED
LedgerServiceIntegrationTest > invariantMetricsAreExported() PASSED
LedgerServiceIntegrationTest > theServiceConnectsAsTheLeastPrivilegeRole() PASSED
LedgerServiceIntegrationTest > databaseDefaultsToUtc() PASSED
LedgerServiceIntegrationTest > flywayAppliedEveryMigration() PASSED
PostingRulesPropertyTest > anySequenceOfPostingsKeepsTheBooksBalanced() PASSED
PostingRulesTest > aMerchantPaymentWithFeeSplitsTheMoneyAndBumpsVersions() PASSED
PostingRulesTest > entriesMustBeInTheAccountsCurrencyAndInThisTenantsBooks() PASSED
PostingRulesTest > aWalletCanNotGoBelowZero() PASSED
PostingRulesTest > aMerchantMayGoNegativeThroughAForcedDebit() PASSED
PostingRulesTest > draftsMustHaveTwoBalancedEntriesWithPositiveAmounts() PASSED
```
