# Stage 5b acceptance run: local

Evidence for the two criteria of Stage 5b. The brief sets none for this stage, so they
are ours:

1. Approvals, declines and the deadline hit one collect request at once. It gets
   exactly one outcome and at most one payment.
2. notification-service is killed while merchants' servers keep failing. No webhook is
   lost, and every repeat can be recognised by its id.

Excerpts are copied from the test reports and command output, trimmed but not edited.
This is a correctness run, not a performance measurement.

## Run

- Commit: `ad3dbf73880c66d998361641855073eaf8d9b992` (`stage-5b-collect-requests`).
  Only documents and the smoke test had changes that weren't committed yet
- Command: `./gradlew --max-workers=2 build --continue`
- Started: 2026-12-28T17:27:02Z, finished: 2026-12-28T17:32:36Z (UTC)
- Result: **BUILD SUCCESSFUL in 5m 33s**
- 97 test classes, 1036 tests, 0 skipped, 0 failures, 0 errors. 1026 of them ran in
  this build. Gradle took the other 10, those of `libs/test-support`, from their last
  run, because nothing they depend on had changed

## Environment

```text
Apple M5, 10 cores, 16 GiB; macOS 27.3.1
Docker 29.10.2 (arm64): 10 CPUs, 7.7 GiB
PostgreSQL 18.6, redis:8.10.3-alpine, apache/kafka:4.4.0, Keycloak 26.8.2 (smoke test only)
```

## Acceptance 1: one outcome, at most one payment

`CollectRequestIntegrationTest` runs 40 rounds. In each one, 8 approvals with different
idempotency keys and 8 declines go for the same request, and the expiry job runs 3
times. In 26 of the rounds the request's time also runs out in the middle of it.

```text
COLLECT 40 rounds of 8 approvals, 8 declines and an expiry at once: {APPROVED=4, DECLINED=16, EXPIRED=20}
```

After each round the test checks that

- one approval succeeded if the request is `APPROVED`, and none otherwise;
- there is one payment for it if it is `APPROVED`, and none otherwise;
- a decline succeeded only if the request is `DECLINED`;
- exactly two events were published: that it was requested, and how it ended.

The numbers of the outcomes differ from run to run. The test fails unless each outcome
occurs, because a race that the same side always wins proves nothing.

## Acceptance 2: no webhook lost, repeats recognisable

`WebhookCrashTest` publishes 240 payment events for 3 merchants and kills
notification-service with `SIGKILL` 4 times, each time while webhooks are on their way.
The merchants' servers refuse everything until the second kill, then about half.

```text
WEBHOOKS notification-service killed 4 times, with [29, 30, 30, 30] webhooks on their way
WEBHOOKS 240 payments of 3 merchants: 368 requests sent, 251 accepted, 11 of them repeats
```

- Every one of the 240 payments reached its merchant, and no other merchant.
- 11 webhooks were accepted twice, because the service died after the merchant's answer
  and before saving it. Nobody can rule that out over HTTP. The repeats carried the
  same id and the same body, so a merchant can ignore them.
- All 368 requests had a valid signature, also after a restart.

## The older crash tests, with this stage's code

```text
CRASH ledger killed 5 times (events waiting at each kill: [224, 172, 188, 150, 144]), consumer killed 2 times
CRASH 1410 wallet entries, 1410 notifications, 1410 distinct
SAGA 517 payments, payment-service killed 4 times and the ledger once, 8777 client retries
```

## The whole stack

`make up` on the database that Stage 7 had left behind, so the five new migrations also
ran on existing data. Then `make smoke`, with the images built from the same commit. The
lines about this stage:

```text
ok    a customer approves a collect request, which pays it
ok    webhooks can't be sent into our own network
SMOKE TEST PASSED
```

Then a real webhook, once by hand. Only for this, notification-service was allowed to
reach the laptop (`WEBHOOKS_TO_ANY_TARGET=true`). A small receiver written in Python
refused the first attempt. It checked the signatures with its own code, not with ours:

```text
payment COMPLETED
answered 503 after 0.0 s, signature ok, same body True, id 01a2bdbd-c0a6-7c05-9961-c953b88a3c16
answered 200 after 5.7 s, signature ok, same body True, id 01a2bdbd-c0a6-7c05-9961-c953b88a3c16
```

Trivy 0.76.2, with CI's settings, found no high or critical problem that has a fix, neither
in the repository nor in the five images.

## Do the tests notice a missing protection?

| Removed for one run | Caught by |
|---|---|
| the row lock on a collect request while it is decided | `CollectRequestIntegrationTest` |
| `FOR UPDATE SKIP LOCKED` when an instance takes webhooks to send | `DeliveryClaimIntegrationTest` |

## Problems this stage's checks found

- **The race wasn't one at first.** Declining is less work than approving, so declines
  won every round in which the time didn't run out first, and no approval ever
  succeeded. The test passed all the same. Now each side starts at a random moment, and
  the test wants to see all three outcomes.
- **The smoke test broke its own next check.** The new part reused a variable that the
  rate-limit check still needed, so 300 requests went to the wrong address. The first
  run failed there, and the second one, with the variable renamed, passed.

## What this doesn't show

- The receivers were on the same machine and spoke plain HTTP. No webhook went to a real
  merchant's server over the internet.
- The pauses between attempts were half a second here. With the real ones, the last of
  the 10 attempts comes after about three days.
- A merchant whose server is down for longer than that has to ask for the webhooks
  again.
- How many webhooks per second one instance can send wasn't measured.
