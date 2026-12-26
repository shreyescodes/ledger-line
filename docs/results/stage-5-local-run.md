# Stage 5 acceptance run: local

Evidence for the Stage 5 criterion "every injected PSP failure mode ends in a
consistent ledger and each breaker state transition is covered by a test".
Excerpts are copied from the test reports and command output, trimmed but not
edited. This is a correctness run, not a performance measurement.

## Run

- Commit: `41119a8815ea39f92743cd3dabcc7278d67a4c93` (`stage-5-payments`)
- Command: `./gradlew build --rerun-tasks --continue --max-workers=4`
- Started: 2026-12-24T19:54:19Z, finished: 2026-12-24T19:57:15Z (UTC)
- Result: **BUILD SUCCESSFUL in 2m 56s**
- 49 test classes, 474 tests, 0 skipped, 0 failures, 0 errors

## Environment

```text
Apple M5, 10 cores, 16 GiB; macOS 27.3.1
Docker 29.10.1 (arm64): 10 CPUs, 7.7 GiB
PostgreSQL 18.6, broker image apache/kafka:4.4.0, Resilience4j 2.4.0
```

## Acceptance: every way the PSP can fail

`PspFailureTest` starts the real ledger-service, payment-service and mock-psp
jars. For each failure mode, a new tenant sends 24 payments of every type from 12
clients while the PSP misbehaves. Then the PSP is repaired, and every payment has
to finish by itself.

After each mode an audit compares three records that were kept independently: the
PSP's, which say what money really moved, payment-service's, and the ledger's. It
works out the expected balances from the PSP's records and checks that:

- each payment the PSP executed is `COMPLETED`, and no other one is;
- each executed payment has exactly one ledger transaction, and nothing else has;
- every account's balance is what the PSP's records say it should be;
- no money is still held, and the ledger's own invariant checks pass;
- each payment was announced on Kafka by exactly one event.

All 22 tests passed. "In doubt" counts payments that were `PSP_UNKNOWN` at some
point, "queued" those that waited as `PENDING_PSP`. The last three columns say how
we learned that a payment had succeeded.

| Failure mode | Ended as | In doubt | Queued | Answer | Webhook | Asking |
|---|---|---:|---:|---:|---:|---:|
| A second webhook claims the opposite | 24 completed | 0 | 0 | 24 | 0 | 0 |
| Declines | 16 compensated, 8 failed | 0 | 0 | 0 | 0 | 0 |
| Says "processing", then succeeds | 24 completed | 24 | 0 | 0 | 24 | 0 |
| Says "processing", then declines | 16 compensated, 8 failed | 24 | 0 | 0 | 0 | 0 |
| Slow, but within our time limit | 24 completed | 0 | 0 | 23 | 1 | 0 |
| Slower than our time limit | 24 completed | 12 | 12 | 10 | 14 | 0 |
| No answer, not executed | 8 compensated, 12 completed, 4 failed | 12 | 12 | 12 | 0 | 0 |
| No answer, but executed | 24 completed | 0 | 12 | 11 | 13 | 0 |
| No answer, executed, webhooks lost | 24 completed | 12 | 12 | 12 | 0 | 12 |
| 503, not executed | 8 compensated, 12 completed, 4 failed | 12 | 12 | 11 | 1 | 0 |
| 500, but executed | 24 completed | 0 | 13 | 11 | 13 | 0 |
| 500, executed, webhooks lost | 24 completed | 12 | 12 | 11 | 1 | 12 |
| Connection breaks, but executed | 24 completed | 0 | 12 | 11 | 13 | 0 |
| Connection breaks, executed, webhooks lost | 24 completed | 12 | 12 | 12 | 0 | 12 |
| 500 after declining | 8 compensated, 12 completed, 4 failed | 0 | 12 | 12 | 0 | 0 |
| Half of the answers lost, webhooks lost | 24 completed | 12 | 3 | 12 | 0 | 12 |
| 500, webhooks lost, status checks fail too | 24 completed | 9 | 15 | 15 | 0 | 9 |
| Processing, webhooks lost | 24 completed | 24 | 0 | 0 | 0 | 24 |
| Processing, webhooks sent twice | 24 completed | 24 | 0 | 0 | 24 | 0 |
| Processing, webhooks out of order | 24 completed | 24 | 0 | 0 | 24 | 0 |
| PSP not running | 24 completed | 0 | 24 | 24 | 0 | 0 |

Some things to read from this:

- **A lost answer is not a failure.** In every mode where the PSP executed the
  payments, all of them completed.
- **Webhooks are often faster than we are.** If the PSP executed a payment and
  only the answer got lost, the webhook settled it while we were still retrying.
  Only where webhooks were lost too did we have to ask.
- **The queue works.** When every request failed, the first 12 payments or so, one
  per client, opened the breaker. The others waited and went out after the repair.
  With the PSP not running, all 24 waited and none was ever in doubt.
- Where payments ended in both ways, the failed ones are those the PSP really
  didn't execute or declined.

In the mode with contradicting webhooks, each of the 24 payments also led to an
incident, and nothing was booked twice. The 22nd test covers two refunds and a
chargeback that is reported twice.

## Acceptance: each breaker transition

| Transition | Test in `ResilientPspGatewayTest` |
|---|---|
| closed to open, too many failures | `closedToOpenWhenTooManyCallsFail` |
| closed to open, too many slow calls | `closedToOpenWhenCallsAreTooSlow` |
| open to half-open, by itself | `openToHalfOpenByItselfAfterAWhile` |
| half-open to closed | `halfOpenToClosedWhenTheTrialCallsWork` |
| half-open to open | `halfOpenToOpenWhenTheTrialCallsFail` |

The log of an earlier `PspFailureTest` run shows the same transitions in the real
service: 13 times closed to open, 14 times open to half-open, 13 times half-open
to closed and once half-open to open.

## kill -9 in the middle of a payment

In `PaymentCrashTest`, 16 clients send payments without a pause and repeat each
request with the same key until they get an answer. payment-service is killed
with `SIGKILL` four times, each time with the PSP misbehaving in another way, and
the ledger once. In the end there must be one payment per request, and the same
audit as above has to pass.

```text
SAGA 457 payments, payment-service killed 4 times and the ledger once, 4837 client retries
SAGA open at a kill: {INITIATED=5, PSP_CONFIRMED=2, PSP_SUBMITTED=5}
SAGA open at a kill: {FUNDS_HELD=1, INITIATED=5, PSP_CONFIRMED=3, PSP_SUBMITTED=7}
SAGA open at a kill: {COMPENSATING=3, FUNDS_HELD=2, INITIATED=4, PSP_CONFIRMED=1, PSP_SUBMITTED=5}
SAGA open at a kill: {COMPENSATING=3, FUNDS_HELD=1, INITIATED=5, PSP_SUBMITTED=7, PSP_UNKNOWN=11}
SAGA 10 payments were at the PSP when their process died; ended as {COMPENSATED=72, COMPLETED=354, FAILED=34}
```

Ten payments were in the worst place, sent or about to be sent and without a
saved answer, and no webhook helped. The restarted service asked the PSP about
them. (The 460 at the end include three payments that filled the accounts.)

Three more runs of this test and of `PspFailureTest`, on the same commit, all
passed. How many payments fit into a run depends on how fast the machine is.

| Run | Payments | Client retries | At the PSP when their process died | Ended as |
|---|---:|---:|---:|---|
| 1 | 260 | 2,664 | 25 | 51 compensated, 187 completed, 25 failed |
| 2 | 351 | 4,741 | 27 | 88 compensated, 226 completed, 40 failed |
| 3 | 352 | 4,283 | 31 | 77 compensated, 240 completed, 38 failed |

## Do the tests notice bugs?

Each bug below was put into a throwaway copy of the code on purpose. First the
end-to-end tests:

| Deliberate bug | What the test saw |
|---|---|
| a timeout counts as a failure | 8 of the failure modes fail: payments that the PSP executed ended as `COMPENSATED` |
| a payment found in `PSP_SUBMITTED` after a crash counts as failed | the crash test fails in the same way |
| a new idempotency key for each attempt at the ledger | 7 payments never finish after the crashes |

Then the integration tests of payment-service:

| Deliberate bug | Caught by |
|---|---|
| a new idempotency key for each attempt at the ledger | `PaymentSagaIntegrationTest` (a fault at any call to the ledger) |
| "not found" is believed at once | `PaymentSagaIntegrationTest` (deadline, crash around the submission) |
| passed checks aren't saved before funds are held | `PaymentSagaIntegrationTest` (checks that passed are not repeated) |
| a worker saves over somebody else's result | `WebhookIntegrationTest` (an answer that never comes) |
| refunds don't lock the original payment | `PaymentApiIntegrationTest` (refunds at the same time), 5 of 5 repetitions |
| a forged signature is accepted | `WebhookIntegrationTest` (what the PSP didn't sign) |

The third and fourth went unnoticed at first. Both tests were written because of
that.

## Problems this stage's checks found

- **Fractional amounts were cut off without an error.** `"amount": 10.5` was
  accepted as `10`, because that is what Jackson does by default. The ledger's API
  had this since Stage 2. Now it is a `400` in all three services, and the same in
  answers from the PSP and the ledger.
- **A repeated refusal wasn't marked as a repeat.** The response was right, but
  `Idempotency-Replayed` was missing.
- **A signed webhook with the body `null` caused a `500`.** Now it is a `400`.
- **A webhook secret that is too short** was noticed only when the first webhook
  arrived. Now the service refuses to start.

## Local stack smoke test

`make up` and `make smoke` against the full Compose stack, with images built from
this commit. The PSP answers the payment with errors only and loses its webhook.
Postgres and Grafana were published on other host ports, because the default ones
were in use.

```text
ok    postgres has one database per service: ledger,notification,payment,postgres,reconciliation,template0,template1
ok    kafka broker answers
ok    redis answers PONG
ok    ledger-service replays a retried write: 2 requests, 1 account
ok    events reach notification-service through kafka, once each: alice MONEY_IN 5000, alice MONEY_OUT 1200, bob MONEY_IN 1200
ok    payment-service finds out about a lost answer: INITIATED > FUNDS_HELD > PSP_SUBMITTED > PSP_UNKNOWN > PSP_CONFIRMED > POSTED > COMPLETED
ok    the ledger has each payment once (debits minus credits): CUSTOMER_WALLET -10000, FEE_REVENUE -800, MERCHANT -39200, PSP_CLEARING 50000
ok    prometheus scrapes all 5 services
ok    grafana reaches prometheus
ok    keycloak serves the ledgerline realm
SMOKE TEST PASSED
```

The five lines saying that each service is ready are left out.

## Test results of this stage

All passed. The rest of the 474 tests are those of earlier stages.

| Module | Test class | Tests |
|---|---|---:|
| e2e-tests | `PspFailureTest` | 22 |
| | `PaymentCrashTest` | 1 |
| libs/common | `WebhookSignatureTest` | 12 |
| services/mock-psp | `PspSimulatorTest` | 12 |
| | `MockPspApiTest` | 8 |
| services/payment-service | `PaymentTest` | 28 |
| | `PostingTest` | 15 |
| | `ResilientPspGatewayTest` | 32 |
| | `HttpLedgerTest` | 10 |
| | `PaymentSagaIntegrationTest` | 78 |
| | `PaymentApiIntegrationTest` | 17 |
| | `WebhookIntegrationTest` | 17 |
| | `WebhookVerifierTest` | 2 |
| | `PaymentSchemaIntegrationTest` | 14 |
