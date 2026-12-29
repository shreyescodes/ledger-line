# Stage 8 acceptance run: CI on `main`

The checks that run by themselves, on GitHub's machines and on the merged code. The fault drill
needs a person and is in the [local run](stage-8-local-run.md). Excerpts are copied from the run's
logs, trimmed but not edited. This is a correctness run, not a performance measurement.

## Run

- Run: https://github.com/shreyescodes/ledger-line/actions/runs/52442322469, attempt 2
- Commit: `10cf76e417017e4b331bb433596f6c7895362508` (`main`, tagged `v0.8`)
- Started: 2026-12-29T03:46:46Z, finished: 2026-12-29T03:57:06Z (UTC)
- Result: **success**. 106 test classes, 1077 tests, 0 skipped, 0 failures, 0 errors

| Job | Result |
|---|---|
| Build and test | success |
| Dependency, secret and config scan | success (from attempt 1) |
| Local stack smoke test | success |
| Image scan (all five services) | success |
| Posting strategy benchmark | skipped |

## The first attempt failed

`PspFailureTest` couldn't start mock-psp, on the same commit:

```text
Web server failed to start. Port 39327 was already in use.
```

The test was at fault, not the service. It looked for a free port, released it, and mock-psp opened
it five seconds later. Linux gives ports from 32768 on to outgoing connections, so another program
could take it in between.

Commit `74fbdef`, which comes after the tag, takes the ports for these tests from below that range.

## The alerts

```text
ok    19 alerts, each with a test, and 20 runbooks
```

## Smoke test of the local stack

The lines about this stage:

```text
ok    logs name the payment, and one trace leads from it to the ledger and through kafka: 0950d08b8ed18506490e91b6b9375eac
ok    prometheus scrapes all 5 services
ok    grafana reaches prometheus and tempo
ok    tempo finds the payment's trace, with the steps of ledger-service, notification-service, payment-service
ok    prometheus knows our rules: 19 alerts, 0 broken rules
ok    every chart has data: 100 queries
SMOKE TEST PASSED
```
