# Stage 3 acceptance run: CI on `main`

The same criteria as in the [local run](stage-3-local-run.md), on GitHub's
machines and on the merged code. Excerpts are copied from the run's logs and
JUnit reports, trimmed but not edited. This is a correctness run, not a
performance measurement.

## Run

- Run: https://github.com/shreyescodes/ledger-line/actions/runs/51540420050
- Commit: `376587501a5c8d9940b0e34a36c5b34e4a8126be` (`main`, tagged `v0.3`)
- Started: 2026-12-24T07:55:51Z, finished: 2026-12-24T08:02:00Z (UTC)
- Result: **success**. 28 test classes, 149 tests, 0 skipped, 0 failures, 0 errors

| Job | Result |
|---|---|
| Build and test | success |
| Dependency, secret and config scan | success |
| Local stack smoke test | success |
| Image scan (all five services) | success |
| Posting strategy benchmark | skipped |

## Environment

```text
Image: ubuntu-24.04
Version: 20261129.29.1
Distribution: temurin
Version: 25.0.5+2
```

## Acceptance: 50 concurrent retries, one effect

```text
IDEMPOTENCY HTTP authorize hold: 50 concurrent retries, 1 executed, 49 replayed, 1 distinct responses, status 201
IDEMPOTENCY HTTP capture hold: 50 concurrent retries, 1 executed, 49 replayed, 1 distinct responses, status 201
IDEMPOTENCY HTTP open account: 50 concurrent retries, 1 executed, 49 replayed, 1 distinct responses, status 201
IDEMPOTENCY HTTP post transaction: 50 concurrent retries, 1 executed, 49 replayed, 1 distinct responses, status 201
IDEMPOTENCY HTTP refused transfer: 50 concurrent retries, 1 executed, 49 replayed, 1 distinct responses, status 422
IDEMPOTENCY HTTP transfer: 50 concurrent retries, 1 executed, 49 replayed, 1 distinct responses, status 201
IDEMPOTENCY HTTP void hold: 50 concurrent retries, 1 executed, 49 replayed, 1 distinct responses, status 200
IDEMPOTENCY OPTIMISTIC: 50 concurrent retries, 1 executed, 49 replayed, 1 distinct responses
IDEMPOTENCY ORDERED_LOCKS: 50 concurrent retries, 1 executed, 49 replayed, 1 distinct responses
IDEMPOTENCY SERIALIZABLE: 50 concurrent retries, 1 executed, 49 replayed, 1 distinct responses
```

## Holds and transfers under concurrency

```text
HOLDS OPTIMISTIC: 600 concurrent operations: {DONE=163, REFUSED=231, ALREADY_RESOLVED=206}
HOLDS ORDERED_LOCKS: 600 concurrent operations: {DONE=174, REFUSED=220, ALREADY_RESOLVED=206}
HOLDS SERIALIZABLE: 600 concurrent operations: {DONE=168, REFUSED=226, ALREADY_RESOLVED=194, GAVE_UP=12}
CONCURRENCY OPTIMISTIC: 1000 transfers, 826 posted, 150 rejected (insufficient funds), 24 gave up, 1941 retries
CONCURRENCY ORDERED_LOCKS: 1000 transfers, 909 posted, 91 rejected (insufficient funds), 0 gave up, 0 retries
CONCURRENCY SERIALIZABLE: 1000 transfers, 858 posted, 121 rejected (insufficient funds), 21 gave up, 1918 retries
```

## Smoke test

```text
ok    ledger-service replays a retried write: 2 requests, 1 account
SMOKE TEST PASSED
```
