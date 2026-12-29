# Stage 8 acceptance run: local

Evidence for the stage's criterion: **an injected fault can be diagnosed from the
dashboards alone.** Excerpts are copied from command output, trimmed but not edited. This
is a correctness run, not a performance measurement.

## Run

- Commit: `a6471be09f71e99a8724e783ddb13262e7c1f1fd` (`stage-8-observability`), after it only documents
  and the script of `make alerts-check` were changed
- Command: `./gradlew --max-workers=2 build --continue`
- Started: 2026-12-28T20:03:09Z, finished: 2026-12-28T20:08:56Z (UTC)
- Result: **BUILD SUCCESSFUL in 5m 46s**
- 106 test classes, 1,077 tests: 0 failures, 0 errors, 0 skipped. 1,032 of them ran in this build. The
  other 45 (`libs/common`) had run a few minutes earlier on the same code, so Gradle didn't repeat them

## Environment

```text
Apple M5, 10 cores, 16 GiB; macOS 27.3.1
Docker 29.10.2 (arm64): 10 CPUs, 7.7 GiB
PostgreSQL 18.6, redis:8.10.3-alpine, apache/kafka:4.4.0
Smoke test and drill also: Keycloak 26.8.2, Prometheus v3.16.0, Grafana 13.3.0
Traces: Tempo 3.1.2
```

## The drill

2026-12-28, 19:14 to 19:56 UTC, on the local stack, with light traffic: one top-up, one
payment, one transfer and one query per second. In each round,
[`fault-drill.sh`](../../infra/compose/fault-drill.sh) picked one of 14 faults at random and
kept it secret. The diagnosis was written down before the script revealed the fault. Only the
dashboards were looked at: no logs, no `docker ps`, no database.

| Round | Diagnosis | What gave it away | Time | Right? |
|---|---|---|---|---|
| 1 | nothing is broken | nothing changed, and no alert after five minutes | 7 min 21 s | yes |
| 2 | the PSP is slow | its calls take seconds, but none fails; the breaker is open | 1 min 42 s | yes |
| 3 | ledger-service is stopped | `ServiceDown`; calls to it fail at once | 1 min 37 s | yes |
| 4 | the PSP is silent, also to status checks | payments in doubt, both breakers open, calls end in the time limit | 1 min 36 s | yes |
| 5 | the PSP answers payments with errors | only the breaker for payments is open, and the errors come quickly | 1 min 36 s | yes |
| 6 | ledger-service is frozen | `DOWN`, but calls to it run into the time limit | 1 min 47 s | yes |
| 7 | the table `payment` is locked | all of payment-service's connections are in use, while the ledger's are fine | 1 min 43 s | yes |
| 8 | the table `inbox` is locked | events wait, notification-service is up, and two connections never come back | 1 min 52 s | yes |
| 9 | a balance was changed by hand | `LedgerInvariantViolated` for balances, but not for transactions | 1 min 18 s | yes |
| 10 | Postgres is frozen | threads wait for the database in three services at once | 1 min 17 s | yes |
| 11 | an event can't be read | one event given up, and nothing waits | 1 min 36 s | yes |
| 12 | Redis is stopped | every request goes through without a rate limit | 1 min 34 s | yes |
| 13 | Kafka is stopped | both outboxes get older from the same moment, and nobody knows the consumers' backlog | 1 min 19 s | yes |
| 14 | notification-service is stopped | `DOWN` | 1 min 19 s | not blind |

The time runs from the fault to the picture that settled it. About 75 seconds of it were
spent waiting, so that the metrics had something to show.

![The overview during the drill](stage-8-drill.png)

The picture was taken afterwards, with the charts that were added during the drill.

### What the system did by itself

Every fault was repaired after one and a half to three minutes. Nobody had to clean up
afterwards:

- After round 2, 289 waiting payments were finished within 34 seconds of the repair.
- After round 4, all 37 payments in doubt were settled by status checks within 81 seconds.
- After round 5, 34 payments that the PSP had never seen stayed in doubt for more than six
  minutes, until the PSP could no longer execute them. Then they were given up. That is on
  purpose ([ADR-0006](../adr/0006-psp-timeouts-are-unknown-outcomes.md)).
- During round 13, payments went on as usual while Kafka was gone.
- At the end no payment was open, no event was waiting and no invariant was violated.

### What the drill changed

The dashboards were good enough for the right answers, but not always at first sight. All of
these are fixed:

| Round | Problem | Now |
|---|---|---|
| 1 | No chart showed that Redis is gone, only an alert after five minutes | a chart of requests without a rate limit. It decided round 12 |
| 2 | The PSP seemed to take up to 5 s, although it was 2.5 s: there was no bucket in between | buckets at 2 s and 3 s, where a call counts as slow and is given up |
| 5 | "Answered: 2 per second", while no payment got through. Those were status checks | the chart only counts payments |
| 7 | The overview said nothing about databases | a chart of threads that wait for one. It decided round 10 |
| 7 | "Oldest payment: 7 minutes" stood still behind the lock and looked like a current number | figures expire after a minute or two (`Reading`) |
| 8 | The overview showed no events that wait for a consumer | a chart of them |
| 11 | "1 event given up", but not when or by whom | a chart over time, by consumer |
| 14 | "**0** events waiting", although the only service that counts them was gone. Grafana showed the last value of a series that had ended | "unknown", here and in every other number |

The last one is the most dangerous, because it looked like good news. The fix for round 7 was
checked by locking the table again, with the new version:

```text
20:00:37 locked
20:01:25 payments_open 0, oldest 0, outbox of payment-service 0
20:01:37 payments_open NaN, oldest NaN, outbox of payment-service 0
20:02:14 repaired
20:02:39 payments_open 0
```

## The whole stack

`make smoke`, with the images built from the same code. The lines about this stage:

```text
ok    logs name the payment, and one trace leads from it to the ledger and through kafka: f4b473f7b7eb2a1edbe90858da7c2f92
ok    prometheus scrapes all 5 services
ok    grafana reaches prometheus
ok    prometheus knows our rules: 19 alerts, 0 broken rules
ok    every chart has data: 100 queries
SMOKE TEST PASSED
```

Trivy 0.76.2, with CI's settings, found no high or critical problem that has a fix, neither in the
repository nor in the five images.

## Traces

Tempo came after the drill, on 2026-12-29, so nobody used traces for the diagnoses above. The code of
the services didn't change for it, only the local stack. `make smoke` again, with one more check:

```text
ok    grafana reaches prometheus and tempo
ok    tempo finds the payment's trace, with the steps of ledger-service, notification-service, payment-service
SMOKE TEST PASSED
```

That payment is the one whose answer the PSP loses. The payment in the picture was made while the PSP
took 2.5 s for each answer, and the breaker was open:

![The trace of a payment that waited](stage-8-trace.png)

The request was answered within 33 ms, with the money reserved. Then the payment waited for 20 s in the
database, where no thread knew about it. When the breaker let it through, it went on in the same
trace, up to the events in notification-service.

- **Tempo stopped, 105 requests in 35 s:** all were accepted, and all 106 payments from that time were
  completed (the script starts with one more). Three services logged three errors each about spans that
  they couldn't send.
- **Memory:** Tempo used 78 MiB after a minute of light traffic.

## The alerts

`make alerts-check`: all rules are valid, each of the 19 alerts has a test in which it fires
and a runbook, every chart that a runbook names exists, and both test files pass. The commands in
the runbooks were tried on the running stack, including sending a dead letter again: the inbox
recognised it as a repeat.

## What this doesn't show

- **The person looking had also written the faults and the dashboards.** They knew the 14
  candidates, and since none came twice, the last rounds had fewer of them. Somebody new to the
  system will need longer, and a real fault isn't on a list.
- There was one fault at a time, and about four requests a second.
- Error budgets of 30 days say little about a stack that has been running for an hour. After
  the first rounds the alerts about them were firing all the time and gave nothing away.
- The alerts are shown, but nobody gets a message.
- Traces weren't part of the drill. Whether they make a diagnosis faster hasn't been measured.
