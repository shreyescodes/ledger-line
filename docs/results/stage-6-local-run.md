# Stage 6 acceptance run: local

Evidence for the Stage 6 criterion "every seeded mismatch is detected,
categorized correctly and reported". Excerpts are copied from the test reports
and command output, trimmed but not edited. This is a correctness run, not a
performance measurement.

## Run

- Commit: `99e4790c6f11e14bb2c8a6c9860aaf7f0fa6551a` (`stage-6-reconciliation`)
- Command: `./gradlew build --rerun-tasks --continue --max-workers=4`
- Started: 2026-12-26T10:14:49Z, finished: 2026-12-26T10:18:15Z (UTC)
- Result: **BUILD SUCCESSFUL in 3m 25s**
- 65 test classes, 701 tests, 0 skipped, 0 failures, 0 errors

## Environment

```text
Apple M5, 10 cores, 16 GiB; macOS 27.3.1
Docker 29.10.1 (arm64): 10 CPUs, 7.7 GiB
PostgreSQL 18.6, broker image apache/kafka:4.4.0, Spring Batch 6.0.7
```

## Acceptance: every planted mistake is found

`ReconciliationTest` starts the real ledger-service, payment-service,
reconciliation-service and mock-psp jars. A new tenant makes 300 payments of every
type, and one chargeback arrives. Then mock-psp writes its settlement file for the
day with 60 mistakes in it, ten of each kind, each about another payment. It tells
the test which ones it planted. reconciliation-service never sees that list.

Three days are reconciled one after the other. In the end, the list of breaks from
the API has to be exactly the list of planted mistakes: the same payments, the
same reasons, none missing and none extra.

| Reason | Planted | Found with this reason | After day 1 | After day 3 |
|---|---:|---:|---|---|
| `AMOUNT_MISMATCH` | 10 | 10 | open | open |
| `CURRENCY_MISMATCH` | 10 | 10 | open | open |
| `DUPLICATE_IN_PSP` | 10 | 10 | open | open |
| `MISSING_IN_LEDGER` | 10 | 10 | open | open |
| `TIMING_DIFF` | 10 | 10 | waiting | resolved by itself, the line came a day late |
| `MISSING_IN_PSP` | 10 | 10 | waiting, as `TIMING_DIFF` | open |

That is why the report for day 1 says `TIMING_DIFF=20`. A line that is missing
today looks the same whether it comes tomorrow or never. A break is counted on the
day it was found, so the ten that turn into `MISSING_IN_PSP` on day 3 are not in
that day's numbers.

```text
RECON 2026-12-26: 307 lines, 267 matched, breaks found on this day by reason now {AMOUNT_MISMATCH=10, CURRENCY_MISMATCH=10, DUPLICATE_IN_PSP=10, MISSING_IN_LEDGER=10, MISSING_IN_PSP=0, TIMING_DIFF=20}, open 60, payments without outcome 1
RECON   {"currency":"INR","opening":0,"booked":2990000,"settled":3000487,"parked":-10681,"closing":194,"settlementTransactionId":...}
RECON   {"currency":"USD","opening":0,"booked":0,"settled":-88,"parked":88,"closing":0,"settlementTransactionId":...}
RECON 2026-12-27: 10 lines, 10 matched, breaks found on this day by reason now {AMOUNT_MISMATCH=0, CURRENCY_MISMATCH=0, DUPLICATE_IN_PSP=0, MISSING_IN_LEDGER=0, MISSING_IN_PSP=0, TIMING_DIFF=0}, open 0, payments without outcome 1
RECON   {"currency":"INR","opening":194,"booked":0,"settled":-167,"parked":0,"closing":361,"settlementTransactionId":...}
RECON   {"currency":"USD","opening":0,"booked":0,"settled":0,"parked":0,"closing":0,"settlementTransactionId":...}
RECON 2026-12-28: 0 lines, 0 matched, breaks found on this day by reason now {AMOUNT_MISMATCH=0, CURRENCY_MISMATCH=0, DUPLICATE_IN_PSP=0, MISSING_IN_LEDGER=0, MISSING_IN_PSP=0, TIMING_DIFF=0}, open 0, payments without outcome 0
RECON   {"currency":"INR","opening":361,"booked":0,"settled":0,"parked":361,"closing":0,"settlementTransactionId":...}
RECON   {"currency":"USD","opening":0,"booked":0,"settled":0,"parked":0,"closing":0,"settlementTransactionId":...}
```

`opening + booked - settled - parked = closing` holds for each day and currency.
Amounts are in minor units. The test also checks that:

- PSP_CLEARING is zero, SETTLEMENT_BANK is what the three files add up to, and
  SUSPENSE is what the open breaks say they parked;
- a payment that payment-service had given up on, but that the PSP had executed,
  is completed because it is in the file, and isn't a break;
- a payment that never reached the PSP stays unknown on days 1 and 2. After day 3
  it is failed or compensated, because it was in no file it could have been in;
- once every break is resolved, SUSPENSE is zero, no posting was made twice, and
  the ledger's own invariant checks pass.

## kill -9 in every phase

`ReconciliationCrashTest` does the same with 600 payments and 240 mistakes, and
kills reconciliation-service with `SIGKILL` six times during the first day and
twice while four people resolve breaks.

```text
RECON killed when IMPORTING: day RUNNING, in step [importLines], 0 postings in the ledger that weren't saved
RECON killed when LOADING_THE_BOOKS: day RUNNING, in step [loadBooks], 0 postings in the ledger that weren't saved
RECON killed when MATCHING: day RUNNING, in step [match], 0 postings in the ledger that weren't saved
RECON killed when POSTING: day RUNNING, in step [post], 21 postings in the ledger that weren't saved
RECON killed when POSTING_MORE: day RUNNING, in step [post], 10 postings in the ledger that weren't saved
RECON killed when POSTING_THE_REST: day RUNNING, in step [post], 6 postings in the ledger that weren't saved
RECON killed while resolving: [{state=OPEN, count=94}, {state=RESOLVED, count=143}, {state=RESOLVING, count=3}]
RECON killed while resolving: [{state=OPEN, count=45}, {state=RESOLVED, count=193}, {state=RESOLVING, count=2}]
```

At the kills, 37 postings had reached the ledger without reconciliation-service
having saved that. After a restart it asked the ledger for each one by its
reference and didn't post it again. The breaks were the same as the planted mistakes, and in
the end every one was resolved, each exactly once.

Three more runs of both tests on the same commit all passed. The kills hit nearly
the same places each time, with 37, 38 and 38 unsaved postings.

`RestartIntegrationTest` goes further, without real processes. It breaks every
single call to another service in four ways (unavailable, answer lost, crash
before, crash after) and compares the result with an undisturbed run.

## Do the tests notice bugs?

Each bug below was put into a throwaway copy of the code on purpose. First the
end-to-end tests:

| Deliberate bug | What the test saw |
|---|---|
| the ledger isn't asked before posting, and each attempt gets a new idempotency key | 45 postings are in the ledger twice |
| a run that a crash left as "started" isn't taken over | the day doesn't go on after a kill |
| a missing item waits three days instead of two | the 10 payments that are `MISSING_IN_PSP` are still `TIMING_DIFF` after day 3 |

The third run had one more bug in it, "a payment that is still being booked counts
as missing". This test didn't show it, because none of its payments is in that
state. The tests of reconciliation-service do, see below.

Then the tests of reconciliation-service:

| Deliberate bug | Caught by |
|---|---|
| of two lines for a payment, neither is taken as the real one | `MatchingTest` |
| a missing item waits three days instead of two | `MismatchIntegrationTest`, `ResolutionIntegrationTest` |
| a line for a payment that was matched on an earlier day isn't a duplicate | `MismatchIntegrationTest`, `MatchingTest` |
| our own settlement postings are compared too | `DaysIntegrationTest` |
| the ledger isn't asked before posting | `RestartIntegrationTest`, `ResolutionIntegrationTest` |
| each posting gets a new idempotency key | `HttpClientsTest` |
| a run that a crash left as "started" isn't taken over | `RestartIntegrationTest` |
| a run whose last commit is in doubt isn't taken over | `RestartIntegrationTest` |
| two runs may work on one tenant | `DaysIntegrationTest` |
| a day may be skipped | `DaysIntegrationTest` |
| the file may change after it was imported | `DaysIntegrationTest` |
| short failures outside of chunks aren't retried | `RestartIntegrationTest` |
| a missing payment is declared "never happened" too early | `DaysIntegrationTest` |
| the same, although we didn't read all files it could be in | `DaysIntegrationTest` |
| the same, although a line with another amount exists | `DaysIntegrationTest` |
| a payment that is still being booked counts as missing | `MismatchIntegrationTest` |
| a refused resolution doesn't open the break again | `ResolutionIntegrationTest` |
| two people can resolve a break at the same time | `ResolutionIntegrationTest` |
| two breaks can be offset although they add up instead of cancelling out | `ResolutionIntegrationTest`, `SettlementBreakTest` |
| a timing difference never becomes anything else | `MismatchIntegrationTest`, `ResolutionIntegrationTest`, `RestartIntegrationTest` |

## Problems this stage's checks found

- **A short outage at the wrong moment stopped a whole run.** Spring Batch's retry
  policy only covers steps that work in chunks. Downloading the file and closing
  the day are single tasks, so they had no retry. Now they do.
- **Moving money to an account was refused** with a `400` unless the request also
  said `"writeOff": false`. Jackson 3 doesn't accept a missing `boolean`.
- **One test could never fail.** It looked for differences caused by our own
  postings on a day that was never reconciled. It was replaced.

## Local stack smoke test

`make up` and `make smoke` against the full Compose stack, with images built from
this commit. The PSP settles a top-up of 500.00 with 501.00.

```text
ok    postgres has one database per service: ledger,notification,payment,postgres,reconciliation,template0,template1
ok    kafka broker answers
ok    redis answers PONG
ok    ledger-service replays a retried write: 2 requests, 1 account
ok    events reach notification-service through kafka, once each: alice MONEY_IN 5000, alice MONEY_OUT 1200, bob MONEY_IN 1200
ok    payment-service finds out about a lost answer: INITIATED > FUNDS_HELD > PSP_SUBMITTED > PSP_UNKNOWN > PSP_CONFIRMED > POSTED > COMPLETED
ok    the ledger has each payment once (debits minus credits): CUSTOMER_WALLET -10000, FEE_REVENUE -800, MERCHANT -39200, PSP_CLEARING 50000
ok    reconciliation-service finds a wrong amount, parks it and resolves it: PSP_CLEARING 0, SETTLEMENT_BANK 50100, SUSPENSE 0
ok    prometheus scrapes all 5 services
ok    grafana reaches prometheus
ok    keycloak serves the ledgerline realm
SMOKE TEST PASSED
```

The five lines saying that each service is ready are left out.

## Vulnerability scan

Trivy 0.76.2 on a clean copy of this commit, with the same settings as in CI
(vulnerabilities, secrets and misconfigurations, `HIGH` and `CRITICAL`, only those
with a fix): nothing found in the nine lockfiles and the Dockerfile. CI also scans
the built images.

## Test results of this stage

All passed. The rest of the 701 tests belong to modules of earlier stages. Among
them are new cases for the ledger's search and for settlement findings.

| Module | Test class | Tests |
|---|---|---:|
| e2e-tests | `ReconciliationTest` | 1 |
| | `ReconciliationCrashTest` | 1 |
| services/mock-psp | `SettlementsTest` | 8 |
| services/reconciliation-service | `ArchitectureTest` | 6 |
| | `BookItemTest` | 14 |
| | `DaysIntegrationTest` | 21 |
| | `HttpClientsTest` | 23 |
| | `MatchingTest` | 14 |
| | `MismatchIntegrationTest` | 22 |
| | `ReconciliationApiIntegrationTest` | 13 |
| | `ReconciliationServiceIntegrationTest` | 4 |
| | `ResolutionIntegrationTest` | 39 |
| | `RestartIntegrationTest` | 8 |
| | `SettlementBreakTest` | 10 |
| | `SettlementFormatTest` | 23 |
| | `WorkedExampleIntegrationTest` | 1 |
