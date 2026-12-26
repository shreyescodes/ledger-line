# Stage 5 acceptance run: CI on `main`

The same criteria as in the [local run](stage-5-local-run.md), on GitHub's
machines and on the merged code. Excerpts are copied from the run's logs and
JUnit reports, trimmed but not edited. This is a correctness run, not a
performance measurement.

## Run

- Run: https://github.com/shreyescodes/ledger-line/actions/runs/51900746321
- Commit: `c31a6bde97b525034ad1f8ada995837342fe6564` (`main`, tagged `v0.5`)
- Started: 2026-12-26T05:06:45Z, finished: 2026-12-26T05:14:59Z (UTC)
- Result: **success**. 49 test classes, 474 tests, 0 skipped, 0 failures, 0 errors

| Job | Result |
|---|---|
| Build and test | success |
| Dependency, secret and config scan | success |
| Local stack smoke test | success |
| Image scan (all five services) | success |
| Posting strategy benchmark | skipped |

## Acceptance: every way the PSP can fail

All 22 tests of `PspFailureTest` passed. The columns are explained in the
[local run](stage-5-local-run.md#acceptance-every-way-the-psp-can-fail).

| Failure mode | Ended as | In doubt | Queued | Answer | Webhook | Asking |
|---|---|---:|---:|---:|---:|---:|
| A second webhook claims the opposite | 24 completed | 0 | 0 | 16 | 8 | 0 |
| Declines | 16 compensated, 8 failed | 0 | 0 | 0 | 0 | 0 |
| Says "processing", then succeeds | 24 completed | 24 | 0 | 0 | 23 | 1 |
| Says "processing", then declines | 16 compensated, 8 failed | 24 | 0 | 0 | 0 | 0 |
| Slow, but within our time limit | 24 completed | 0 | 0 | 20 | 4 | 0 |
| Slower than our time limit | 24 completed | 12 | 12 | 8 | 16 | 0 |
| No answer, not executed | 8 compensated, 12 completed, 4 failed | 12 | 12 | 8 | 4 | 0 |
| No answer, but executed | 24 completed | 0 | 12 | 9 | 15 | 0 |
| No answer, executed, webhooks lost | 24 completed | 12 | 12 | 12 | 0 | 12 |
| 503, not executed | 8 compensated, 12 completed, 4 failed | 12 | 12 | 9 | 3 | 0 |
| 500, but executed | 24 completed | 0 | 12 | 9 | 15 | 0 |
| 500, executed, webhooks lost | 24 completed | 12 | 12 | 9 | 3 | 12 |
| Connection breaks, but executed | 24 completed | 0 | 12 | 11 | 13 | 0 |
| Connection breaks, executed, webhooks lost | 24 completed | 12 | 12 | 10 | 2 | 12 |
| 500 after declining | 8 compensated, 12 completed, 4 failed | 0 | 12 | 11 | 1 | 0 |
| Half of the answers lost, webhooks lost | 24 completed | 11 | 1 | 13 | 0 | 11 |
| 500, webhooks lost, status checks fail too | 24 completed | 12 | 12 | 10 | 2 | 12 |
| Processing, webhooks lost | 24 completed | 24 | 0 | 0 | 0 | 24 |
| Processing, webhooks sent twice | 24 completed | 24 | 0 | 0 | 24 | 0 |
| Processing, webhooks out of order | 24 completed | 24 | 0 | 0 | 24 | 0 |
| PSP not running | 24 completed | 0 | 24 | 24 | 0 | 0 |

## Killing payment-service under load

```text
SAGA 287 payments, payment-service killed 4 times and the ledger once, 12253 client retries
SAGA open at a kill: {INITIATED=3, PSP_CONFIRMED=3, PSP_SUBMITTED=9}
SAGA open at a kill: {INITIATED=7, POSTED=2, PSP_CONFIRMED=3, PSP_SUBMITTED=4, PSP_UNKNOWN=6}
SAGA open at a kill: {COMPENSATING=2, INITIATED=10, PSP_SUBMITTED=4}
SAGA open at a kill: {INITIATED=4, PSP_CONFIRMED=11, PSP_SUBMITTED=8, PSP_UNKNOWN=8}
SAGA 21 payments were at the PSP when their process died; ended as {COMPENSATED=35, COMPLETED=236, FAILED=19}
```

(The 290 at the end include three payments that filled the accounts.)

## Killing the event relay

```text
CRASH ledger killed 5 times (events waiting at each kill: [244, 198, 208, 264, 198]), consumer killed 2 times
CRASH 926 transfers over HTTP, 5529 client retries, 1883 events in the outbox
CRASH 2680 messages in Kafka: 1883 distinct events, 797 repeats
CRASH 1862 wallet entries, 1862 notifications, 1862 distinct
```
