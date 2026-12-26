# Stage 4 acceptance run: CI on `main`

The same criteria as in the [local run](stage-4-local-run.md), on GitHub's
machines and on the merged code. Excerpts are copied from the run's logs and
JUnit reports, trimmed but not edited. This is a correctness run, not a
performance measurement.

## Run

- Run: https://github.com/shreyescodes/ledger-line/actions/runs/51614454263
- Commit: `cea7a349e1cd3d60b83daaa3d5ab763f9aa944df` (`main`, tagged `v0.4`)
- Started: 2026-12-24T15:25:51Z, finished: 2026-12-24T15:32:36Z (UTC)
- Result: **success**. 35 test classes, 202 tests, 0 skipped, 0 failures, 0 errors

| Job | Result |
|---|---|
| Build and test | success |
| Dependency, secret and config scan | success |
| Local stack smoke test | success |
| Image scan (all five services) | success |
| Posting strategy benchmark | skipped |

## Acceptance: killing the relay mid-flight

```text
CRASH ledger killed 5 times (events waiting at each kill: [66, 8, 42, 76, 88]), consumer killed 2 times
CRASH 993 transfers over HTTP, 17636 client retries, 2017 events in the outbox
CRASH 2161 messages in Kafka: 2017 distinct events, 144 repeats
CRASH 1996 wallet entries, 1996 notifications, 1996 distinct
```

## Events under concurrency, each posting strategy

```text
EVENTS ORDERED_LOCKS: 273 transfers posted, 27 refused, 550 entry events
EVENTS OPTIMISTIC: 194 transfers posted, 106 refused, 392 entry events
EVENTS SERIALIZABLE: 229 transfers posted, 71 refused, 462 entry events
```
