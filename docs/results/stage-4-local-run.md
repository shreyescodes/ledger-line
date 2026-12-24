# Stage 4 acceptance run: local

Evidence for the Stage 4 criterion "killing the relay mid-flight loses and
duplicates nothing". Excerpts are copied from the test reports and command
output, trimmed but not edited. This is a correctness run, not a performance
measurement.

## Run

- Commit: `dedfcfa628043f26a56607f3d91af10ae2cd477f` (`stage-4-events`)
- Command: `./gradlew build --rerun-tasks --continue --max-workers=4`
- Started: 2026-12-24T14:52:59Z, finished: 2026-12-24T14:54:04Z (UTC)
- Result: **BUILD SUCCESSFUL in 1m 4s**
- 35 test classes, 202 tests, 0 skipped, 0 failures, 0 errors

## Environment

```text
Apple M5, 10 cores, 16 GiB; macOS 27.3.1
Docker 29.10.1 (arm64): 10 CPUs, 7.7 GiB
PostgreSQL 18.6, broker image apache/kafka:4.4.0, Kafka clients 4.2.2
```

## Acceptance: kill -9, again and again

`RelayCrashTest` starts the real ledger-service and notification-service jars as
separate processes. 16 clients send transfers over HTTP and retry with the same
idempotency key until they get an answer. Five times the test waits for the
first message of a new batch to reach Kafka and kills the ledger with `SIGKILL`.
It also kills the consumer twice. Then it compares three places: the ledger's
entries, the messages in Kafka and the consumer's notifications.

```text
CRASH ledger killed 5 times (events waiting at each kill: [170, 268, 204, 18, 398]), consumer killed 2 times
CRASH 1274 transfers over HTTP, 5159 client retries, 2579 events in the outbox
CRASH 3583 messages in Kafka: 2579 distinct events, 1004 repeats
CRASH 2558 wallet entries, 2558 notifications, 2558 distinct
```

1,004 of the messages in Kafka were repeats, because the relay died after sending
events and before marking them. Even so, each of the 2,558 wallet entries led to exactly
one notification. The test also asserts that:

- every transfer a client got an answer for was posted, once, and no others were;
- every event in the outbox reached Kafka;
- leaving repeats aside, each account's entries came in the order of its history;
- nothing went to the retry or dead-letter topics.

The number of transfers differs between runs, because it depends on how fast the
machine is. Six more runs, two at a time, on commit `9437c1a` (since then only an
assertion of this test and the benchmark's settings changed), all passed:

| Run | Transfers | Messages in Kafka | Repeats | Wallet entries | Notifications |
|---|---:|---:|---:|---:|---:|
| 1 | 1,556 | 4,351 | 1,208 | 3,122 | 3,122 |
| 2 | 1,426 | 4,005 | 1,122 | 2,862 | 2,862 |
| 3 | 1,982 | 5,188 | 1,193 | 3,974 | 3,974 |
| 4 | 1,916 | 5,347 | 1,484 | 3,842 | 3,842 |
| 5 | 2,189 | 6,037 | 1,628 | 4,388 | 4,388 |
| 6 | 1,872 | 5,239 | 1,464 | 3,754 | 3,754 |

## Do the tests notice bugs?

Each bug below was put into a throwaway copy of the code on purpose. First the
crash test, against the two mistakes it exists for:

| Deliberate bug | What the crash test saw | Failed assertion |
|---|---|---|
| the inbox ignores that it has seen an event | 4,044 wallet entries, 5,731 notifications | every entry led to exactly one notification |
| the relay marks events first and sends them afterwards | 5,547 events in the outbox, 5,173 in Kafka | every event reached Kafka |

Then the integration tests:

| Deliberate bug | Caught by |
|---|---|
| the inbox ignores that it has seen an event | `InboxIntegrationTest` (three tests), `OutboxRelayIntegrationTest` (crash) |
| the inbox row commits before the effect | `InboxIntegrationTest` (an event can be handled again after a failure) |
| the relay continues after the last published number | `OutboxRelayIntegrationTest` (event from a slow transaction) |
| no lock around the relay | `OutboxRelayIntegrationTest` (only one relay works at a time) |
| a refused batch is marked as published | `OutboxRelayIntegrationTest` (the broker refuses an event) |
| a lost database counts as a normal failure | notification-service `LedgerEventsIntegrationTest` (outage) |

## Events under concurrency, each posting strategy

300 transfers between two wallets on 16 threads. The events must match the posted
entries exactly (two per transfer, plus four for funding the wallets), each
account's in order. A transfer that didn't happen must not be announced.

```text
EVENTS ORDERED_LOCKS: 273 transfers posted, 27 refused, 550 entry events
EVENTS OPTIMISTIC: 253 transfers posted, 47 refused, 510 entry events
EVENTS SERIALIZABLE: 249 transfers posted, 51 refused, 502 entry events
```

## Problems this stage's checks found

- **A database outage could push events towards the dead letters.** When a
  connection dies in the middle of a transaction, the rollback fails too and
  Spring reports only that. The consumer didn't recognise it as an outage and
  used the retry topics, which run out. Fixed, with a test that stops the
  database.
- **Events waiting for more than a minute after a consumer was killed.** Kafka
  keeps a dead consumer's partitions for 45 seconds by default, and two kills in
  a row added up. Now 15 seconds.
- **Four known vulnerabilities (HIGH)** in two libraries that `kafka-clients`
  brings in. Both were raised to their patched versions, and the Trivy scan is
  clean.

## Starting without Kafka

Done by hand on the Compose stack: start only Postgres and the ledger, open two
accounts, post three top-ups, then start Kafka and notification-service.

```text
waiting in outbox: 8
outbox_lag_seconds{application="ledger-service"} 6.169
{"components":{"db":{"status":"UP"},"readinessState":{"status":"UP"}},"status":"UP"}
kafka and consumer up: 0
after 1s: notifications 3, amounts 1,2,3, waiting 0
```

## Local stack smoke test

`make smoke` against the full Compose stack, with images built from this commit.
Postgres and Grafana were published on other host ports, because the default ones
were in use.

```text
ok    postgres has one database per service: ledger,notification,payment,postgres,reconciliation,template0,template1
ok    kafka broker answers
ok    redis answers PONG
ok    ledger-service ready: {"components":{"db":{"status":"UP"},"readinessState":{"status":"UP"}},"status":"UP"}
ok    payment-service ready: {"components":{"db":{"status":"UP"},"readinessState":{"status":"UP"}},"status":"UP"}
ok    mock-psp ready: {"components":{"readinessState":{"status":"UP"}},"status":"UP"}
ok    reconciliation-service ready: {"components":{"readinessState":{"status":"UP"}},"status":"UP"}
ok    notification-service ready: {"components":{"db":{"status":"UP"},"readinessState":{"status":"UP"}},"status":"UP"}
ok    ledger-service replays a retried write: 2 requests, 1 account
ok    events reach notification-service through kafka, once each: alice MONEY_IN 5000, alice MONEY_OUT 1200, bob MONEY_IN 1200
ok    prometheus scrapes all 5 services
ok    grafana reaches prometheus
ok    keycloak serves the ledgerline realm
SMOKE TEST PASSED
```

## Test results of this stage

All passed. The rest of the 202 tests are those of earlier stages, listed in
their own results.

```text
e2e-tests: RelayCrashTest > killingTheRelayMidFlightLosesAndDuplicatesNothing()
libs/messaging: EventCodecTest > ignoresFieldsItDoesNotKnow()
libs/messaging: EventCodecTest > readsBackWhatItWrote()
libs/messaging: EventCodecTest > writesPlainJsonAndLeavesAbsentValuesOut()
libs/messaging: EventCodecTest > rejectsDataThatDoesNotFit()
libs/messaging: EventCodecTest > [1] message = null
libs/messaging: EventCodecTest > [2] message = ""
libs/messaging: EventCodecTest > [3] message = "not json"
libs/messaging: EventCodecTest > [4] message = "null"
libs/messaging: EventCodecTest > [5] message = "[]"
libs/messaging: EventCodecTest > [6] message = "42"
libs/messaging: EventCodecTest > [7] message = "{}"
libs/messaging: EventCodecTest > [8] message = "{\"id\":\"nope\"}"
libs/messaging: EventSchemasTest > "removing a property"
libs/messaging: EventSchemasTest > "changing a type"
libs/messaging: EventSchemasTest > "adding a required property"
libs/messaging: EventSchemasTest > "making a property optional"
libs/messaging: EventSchemasTest > "adding an enum value"
libs/messaging: EventSchemasTest > "tightening a limit"
libs/messaging: EventSchemasTest > [1] released = ledger.account.opened 1.0
libs/messaging: EventSchemasTest > [2] released = ledger.entry.posted 1.0
libs/messaging: EventSchemasTest > [3] released = ledger.hold.changed 1.0
libs/messaging: EventSchemasTest > everyMinorVersionIsCompatibleWithTheOneBefore()
libs/messaging: EventSchemasTest > addingAnOptionalPropertyIsCompatible()
libs/messaging: InboxIntegrationTest > afterAFailureTheEventCanBeHandledAgain()
libs/messaging: InboxIntegrationTest > eventsAreForgottenOnlyAfterTheCutoff()
libs/messaging: InboxIntegrationTest > aRepeatDoesNothing()
libs/messaging: InboxIntegrationTest > fiftyDeliveriesAtTheSameMomentHaveOneEffect()
libs/messaging: InboxIntegrationTest > consumersDoNotShareTheirInbox()
libs/messaging: OutboxRelayIntegrationTest > everyEventArrivesOnceAndInOrderWhenNothingGoesWrong()
libs/messaging: OutboxRelayIntegrationTest > aCrashAfterTheBrokerConfirmedRepeatsEventsButNotTheirEffects()
libs/messaging: OutboxRelayIntegrationTest > lagIsTheAgeOfTheOldestWaitingEvent()
libs/messaging: OutboxRelayIntegrationTest > cleanupDeletesOldPublishedEventsAndNeverAWaitingOne()
libs/messaging: OutboxRelayIntegrationTest > anEventExistsOnlyIfItsChangeCommitted()
libs/messaging: OutboxRelayIntegrationTest > anEventFromASlowTransactionIsNotSkipped()
libs/messaging: OutboxRelayIntegrationTest > onlyOneRelayWorksAtATimeAndAnotherTakesOverWhenItDies()
libs/messaging: OutboxRelayIntegrationTest > aKeysEventsKeepTheOrderOfTheTransactionsThatMadeThem()
libs/messaging: OutboxRelayIntegrationTest > whenTheBrokerRefusesAnEventItAndTheOnesAfterItStay()
services/ledger-service: LedgerEventsIntegrationTest > whileKafkaIsDownTheLedgerKeepsPostingAndTheEventsComeLater()
services/ledger-service: LedgerEventsIntegrationTest > anAccountsHistoryArrivesInOrderAndMatchesTheSchemas()
services/ledger-service: LedgerEventsIntegrationTest > ORDERED_LOCKS
services/ledger-service: LedgerEventsIntegrationTest > OPTIMISTIC
services/ledger-service: LedgerEventsIntegrationTest > SERIALIZABLE
services/ledger-service: LedgerEventsIntegrationTest > refusalsAndRepeatedRequestsAnnounceNothing()
services/notification-service: LedgerEventsIntegrationTest > anEntryOnAWalletBecomesANotification()
services/notification-service: LedgerEventsIntegrationTest > garbageGoesStraightToTheDeadLettersAndTheNextEventGoesAhead()
services/notification-service: LedgerEventsIntegrationTest > anEventThatNeverWorksEndsInTheDeadLettersAndCanBeReplayedSafely()
services/notification-service: LedgerEventsIntegrationTest > anOutageOfTheDatabaseDelaysEventsButKillsNone()
services/notification-service: LedgerEventsIntegrationTest > aStubbornEventIsRetriedWithoutHoldingUpTheOthers()
services/notification-service: LedgerEventsIntegrationTest > everyDocumentedEventCanBeRead()
services/notification-service: LedgerEventsIntegrationTest > acmesOwnAccountsGetNoNotification()
services/notification-service: LedgerEventsIntegrationTest > theSameEventFiveTimesIsOneNotification()
services/notification-service: NotificationActuatorTest > livenessIsUp()
services/notification-service: NotificationActuatorTest > prometheusMetricsAreTaggedWithTheApplicationName()
services/notification-service: NotificationActuatorTest > readinessIsUpWithItsComponents()
```
