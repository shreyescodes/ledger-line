# Stage 6 acceptance run: CI on `main`

The same criteria as in the [local run](stage-6-local-run.md), on GitHub's
machines and on the merged code. Excerpts are copied from the run's logs and
JUnit reports, trimmed but not edited. This is a correctness run, not a
performance measurement.

## Run

- Run: https://github.com/shreyescodes/ledger-line/actions/runs/51991463083
- Commit: `d4bd94e3d22ed37578fcc36c06315b26c0ef0116` (`main`, tagged `v0.6`)
- Started: 2026-12-26T18:41:16Z, finished: 2026-12-26T18:49:05Z (UTC)
- Result: **success**. 65 test classes, 701 tests, 0 skipped, 0 failures, 0 errors

| Job | Result |
|---|---|
| Build and test | success |
| Dependency, secret and config scan | success |
| Local stack smoke test | success |
| Image scan (all five services) | success |
| Posting strategy benchmark | skipped |

## Acceptance: every planted mistake

`ReconciliationTest` passed. It plants 60 mistakes of six kinds in the PSP's
files and compares what is found with what was planted, break by break.

```text
RECON 2026-12-26: 307 lines, 267 matched, breaks found on this day by reason now {AMOUNT_MISMATCH=10, CURRENCY_MISMATCH=10, DUPLICATE_IN_PSP=10, MISSING_IN_LEDGER=10, MISSING_IN_PSP=0, TIMING_DIFF=20}, open 60, payments without outcome 1
RECON 2026-12-27: 10 lines, 10 matched, breaks found on this day by reason now {AMOUNT_MISMATCH=0, CURRENCY_MISMATCH=0, DUPLICATE_IN_PSP=0, MISSING_IN_LEDGER=0, MISSING_IN_PSP=0, TIMING_DIFF=0}, open 0, payments without outcome 1
RECON 2026-12-28: 0 lines, 0 matched, breaks found on this day by reason now {AMOUNT_MISMATCH=0, CURRENCY_MISMATCH=0, DUPLICATE_IN_PSP=0, MISSING_IN_LEDGER=0, MISSING_IN_PSP=0, TIMING_DIFF=0}, open 0, payments without outcome 0
```

(The first line still counts the ten payments that the PSP never settles as
`TIMING_DIFF`. They become `MISSING_IN_PSP` when the time for them is up.)

## Killing reconciliation-service

`ReconciliationCrashTest` passed: 8 kills with `SIGKILL`. 38 postings were in
the ledger but not saved here when the process died, and none was doubled.

```text
RECON killed when IMPORTING: day RUNNING, in step [importLines], 0 postings in the ledger that weren't saved
RECON killed when LOADING_THE_BOOKS: day RUNNING, in step [loadBooks], 0 postings in the ledger that weren't saved
RECON killed when MATCHING: day RUNNING, in step [match], 0 postings in the ledger that weren't saved
RECON killed when POSTING: day RUNNING, in step [post], 21 postings in the ledger that weren't saved
RECON killed when POSTING_MORE: day RUNNING, in step [post], 10 postings in the ledger that weren't saved
RECON killed when POSTING_THE_REST: day RUNNING, in step [post], 7 postings in the ledger that weren't saved
RECON killed while resolving: [{state=OPEN, count=96}, {state=RESOLVED, count=140}, {state=RESOLVING, count=4}]
RECON killed while resolving: [{state=OPEN, count=47}, {state=RESOLVED, count=191}, {state=RESOLVING, count=2}]
```

## Smoke test of the local stack

```text
ok    ledger-service replays a retried write: 2 requests, 1 account
ok    events reach notification-service through kafka, once each: alice MONEY_IN 5000, alice MONEY_OUT 1200, bob MONEY_IN 1200
ok    payment-service finds out about a lost answer: INITIATED > FUNDS_HELD > PSP_SUBMITTED > PSP_UNKNOWN > PSP_CONFIRMED > POSTED > COMPLETED
ok    the ledger has each payment once (debits minus credits): CUSTOMER_WALLET -10000, FEE_REVENUE -800, MERCHANT -39200, PSP_CLEARING 50000
ok    reconciliation-service finds a wrong amount, parks it and resolves it: PSP_CLEARING 0, SETTLEMENT_BANK 50100, SUSPENSE 0
SMOKE TEST PASSED
```
