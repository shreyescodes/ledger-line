# Stage 5b acceptance run: CI on `main`

The same criteria as in the [local run](stage-5b-local-run.md), on GitHub's machines
and on the merged code. Excerpts are copied from the run's logs and JUnit reports,
trimmed but not edited. This is a correctness run, not a performance measurement.

## Run

- Run: https://github.com/shreyescodes/ledger-line/actions/runs/52352253053, attempt 2
- Commit: `fff16cc050e9d6b622baf18570bff2e8fd6233bd` (`main`, tagged `v0.7.1`)
- Started: 2026-12-28T18:07:48Z, finished: 2026-12-28T18:17:57Z (UTC)
- Result: **success**. 97 test classes, 1036 tests, 0 skipped, 0 failures, 0 errors

| Job | Result |
|---|---|
| Build and test | success |
| Dependency, secret and config scan | success |
| Local stack smoke test | success |
| Image scan (all five services) | success |
| Posting strategy benchmark | skipped |

## The first attempt failed

One of the 1036 tests failed on the same commit, `PaymentCrashTest` from Stage 5:

```text
java.lang.IllegalStateException: http://localhost:38185/v1/payments never succeeded: java.net.ConnectException
```

The test was at fault, not the service. It kills payment-service four times, and used
to wait 1.5 seconds after a restart before the next kill. On this machine the service
needed 20 to 42 seconds for each start, and was then up for only a few seconds. One
client got no answer in any of these gaps, and gave up after two minutes.

Commit `7262771`, which comes after the tag, lets each kill wait until every client has
had an answer. With all times shortened, the old test failed with the same kind of
error, and the new one passed.

## Acceptance 1: one outcome, at most one payment

```text
COLLECT 40 rounds of 8 approvals, 8 declines and an expiry at once: {APPROVED=3, DECLINED=11, EXPIRED=26}
```

## Acceptance 2: no webhook lost, repeats recognisable

```text
WEBHOOKS notification-service killed 4 times, with [14, 30, 30, 30] webhooks on their way
WEBHOOKS 240 payments of 3 merchants: 368 requests sent, 260 accepted, 20 of them repeats
```

## Smoke test of the local stack

The lines about this stage:

```text
ok    a customer approves a collect request, which pays it
ok    webhooks can't be sent into our own network
SMOKE TEST PASSED
```
