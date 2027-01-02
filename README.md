# Ledgerline

A double-entry payments ledger and payment-orchestration platform, built to be
provably correct under concurrency, retries and failures. Money, banks and the
PSP are simulated; this is not real UPI/NPCI.

**Status:** Stages 0 to 10 are done. Next is Stage 11, the deployment to AWS.

## Dashboard walkthrough

Watch five simultaneous requests produce a single ₹125 transfer. Then follow
a ₹1 settlement mismatch through reconciliation and verify the updated ledger.

[![Play the 2 minute 45 second captioned Ledgerline walkthrough](docs/demo/preview.png)][walkthrough]

**[Watch the silent, captioned video][walkthrough]** ·
[Download MP4](https://github.com/shreyescodes/ledger-line/raw/cf086009db00c6da6a7ae4b4e09ac08ac5103590/docs/demo/walkthrough.mp4) ·
[Read the transcript](docs/demo/README.md) ·
[View the recorded dashboard](https://github.com/shreyescodes/ledger-line/tree/84b8eb30ef28e5cd96d1bf182232be9ce59aa77a/web/ops-dashboard)

<details>
<summary>Jump to a chapter</summary>

| Start | Workflow |
| --- | --- |
| [0:03](https://cdn.jsdelivr.net/gh/shreyescodes/ledger-line@cf086009db00c6da6a7ae4b4e09ac08ac5103590/docs/demo/walkthrough.mp4#t=3) | Sign in and select a demo tenant |
| [0:11](https://cdn.jsdelivr.net/gh/shreyescodes/ledger-line@cf086009db00c6da6a7ae4b4e09ac08ac5103590/docs/demo/walkthrough.mp4#t=11) | Follow the live feed and investigate a failed payment |
| [0:37](https://cdn.jsdelivr.net/gh/shreyescodes/ledger-line@cf086009db00c6da6a7ae4b4e09ac08ac5103590/docs/demo/walkthrough.mp4#t=37) | Trace a top-up to the wallet statement |
| [0:51](https://cdn.jsdelivr.net/gh/shreyescodes/ledger-line@cf086009db00c6da6a7ae4b4e09ac08ac5103590/docs/demo/walkthrough.mp4#t=51) | Simulate a provider error and test duplicate requests |
| [1:27](https://cdn.jsdelivr.net/gh/shreyescodes/ledger-line@cf086009db00c6da6a7ae4b4e09ac08ac5103590/docs/demo/walkthrough.mp4#t=87) | Resolve a settlement mismatch and review the audit trail |
| [1:53](https://cdn.jsdelivr.net/gh/shreyescodes/ledger-line@cf086009db00c6da6a7ae4b4e09ac08ac5103590/docs/demo/walkthrough.mp4#t=113) | Verify ledger invariants and check service health |
| [2:10](https://cdn.jsdelivr.net/gh/shreyescodes/ledger-line@cf086009db00c6da6a7ae4b4e09ac08ac5103590/docs/demo/walkthrough.mp4#t=130) | Switch themes and explore the mobile layout |
| [2:28](https://cdn.jsdelivr.net/gh/shreyescodes/ledger-line@cf086009db00c6da6a7ae4b4e09ac08ac5103590/docs/demo/walkthrough.mp4#t=148) | Inspect the same records as a read-only viewer |

</details>

[walkthrough]: https://cdn.jsdelivr.net/gh/shreyescodes/ledger-line@cf086009db00c6da6a7ae4b4e09ac08ac5103590/docs/demo/walkthrough.mp4

## How it works

The ledger posts double-entry transactions with
database-enforced invariants, reserves money with holds, makes every write safe
to retry, and announces every change through Kafka. payment-service runs
payments, refunds and chargebacks against a simulated PSP that can be told to
misbehave, and its books match the PSP's afterwards. Merchants can ask customers
for money at an address like `alice@acme`. reconciliation-service compares the
ledger with the PSP's daily settlement files, parks what it can't explain, and
lets people resolve it. notification-service tells merchants about their payments
through signed webhooks, and keeps trying until they arrive. Every call needs an
access token, and Postgres itself keeps the tenants apart, even if a query
forgets to. Dashboards, alerts and a runbook for each alert say what is wrong when
something is. Operators follow payments and check the books in a web dashboard. Load
tests show what a busy merchant costs, and such a merchant can have several balances,
so that the ledger takes more postings to it at once.

## Start here

- [ledgerline.md](ledgerline.md): the project brief and stage plan.
- [DOMAIN.md](DOMAIN.md): the money model, covering accounts, holds, the
  payment saga, reconciliation, invariants and worked examples.
- [docs/adr/](docs/adr/README.md): architecture decision records.
- [docs/slo.md](docs/slo.md) and [docs/runbooks/](docs/runbooks/README.md): what we promise, and
  what to do when an alert fires.
- [docs/security.md](docs/security.md): who may do what, what enforces it, and the
  OWASP API Security Top 10.

## Run it locally

You need Docker (with Compose v2), Java 21 or newer to run Gradle (Gradle
downloads JDK 25 for the build itself), and `make`.

```sh
make up       # build the jars, start everything, wait until all containers are healthy
make smoke    # check the stack end to end (needs jq)
make down     # stop (make clean also deletes the database volume)
```

| What | Where |
|---|---|
| ledger-service, payment-service, mock-psp, reconciliation-service, notification-service | http://localhost:8081 to 8085 (`/actuator/health/readiness`, `/actuator/prometheus`) |
| Operations dashboard | http://localhost:5173 |
| Prometheus | http://localhost:9090 |
| Grafana | http://localhost:3000 (credentials in `infra/compose/.env`; port taken? set `GRAFANA_HOST_PORT` there) |
| Keycloak | http://localhost:8180 (realm `ledgerline`) |
| Postgres | `localhost:5432`, one database per service (port taken? set `POSTGRES_HOST_PORT` in `infra/compose/.env`) |
| Kafka | `localhost:19092` |
| Redis | `localhost:6379` |

`make up` creates `infra/compose/.env` from `.env.example`, and adds settings that
an older one lacks. Those are throwaway local credentials; real secrets never go in
the repo.

The operations dashboard shows tenant payments, ledger entries and balances,
and reconciliation breaks. It also shows deployment-wide metrics and includes
an idempotency test for simulated transfers. For sign-in and demo setup, see
the [dashboard guide](web/ops-dashboard/README.md).

## Access tokens

Every call needs a token from Keycloak
([ADR-0030](docs/adr/0030-tokens-name-the-tenant.md)). It says who calls, what they
may do and, for a tenant's application, which tenant they are. Tokens are valid for
five minutes.

```sh
# A tenant's application. Prints TENANT_ID, CLIENT_ID and CLIENT_SECRET.
eval "$(infra/compose/new-tenant.sh my-shop)"
shop=$(CLIENT_SECRET=$CLIENT_SECRET infra/compose/token.sh "$CLIENT_ID")

# Our own scripts and people. They may act for any tenant, and say for which.
ops=$(infra/compose/token.sh operations)

curl localhost:8081/v1/accounts -H "Authorization: Bearer $ops" -H "X-Tenant-Id: $TENANT_ID" \
  -H "Idempotency-Key: $(uuidgen)" -H 'Content-Type: application/json' \
  -d '{"type": "MERCHANT", "currency": "INR"}'
```

| Scope | Allows |
|---|---|
| `payments:read`, `payments:write` | paying, refunding, payment addresses and collect requests; for a tenant's application |
| `webhooks:read`, `webhooks:write` | saying where webhooks go; for a tenant's application |
| `payments:settle` | telling payment-service what a settlement file says; for reconciliation-service |
| `ledger:read`, `ledger:write` | the ledger API; for our own services and operators |
| `reconciliation:read`, `reconciliation:run`, `reconciliation:resolve` | the reconciliation API; for operators |
| `tenants:act` | naming the tenant in `X-Tenant-Id`; for our own services and operators |

[docs/security.md](docs/security.md) says what protects what, and what doesn't.

## Ledger API (ledger-service, port 8081)

Tenants don't call the ledger themselves, so every call has an `X-Tenant-Id` header
and a token with `tenants:act`. Every `POST` also needs an `Idempotency-Key` header.
Amounts are integers in minor units, so `100000` is ₹1,000.00.

| Call | What it does |
|---|---|
| `POST /v1/accounts` | open an account: `{"type": "CUSTOMER_WALLET", "currency": "INR"}` |
| `GET /v1/accounts/{id}` | account with ledger, held and available balance |
| `PUT /v1/accounts/{id}/parts` | share the postings to a busy merchant among up to 16 balances: `{"parts": 8}`, with an `Idempotency-Key` ([ADR-0048](docs/adr/0048-a-busy-merchant-can-have-several-balances.md)) |
| `GET /v1/accounts/{id}/entries?after=0&limit=50` | statement, keyset-paginated by `accountSeq` |
| `POST /v1/transactions` | post a balanced transaction (2 to 50 entries) |
| `POST /v1/transfers` | move value between two accounts of the same category |
| `POST /v1/holds` | reserve money: `{"accountId": "...", "amount": 25000, "currency": "INR"}`, optionally with `reference` and `expiresAt` |
| `GET /v1/holds/{id}` | a hold and its status: `ACTIVE`, `CAPTURED`, `VOIDED` or `EXPIRED` |
| `POST /v1/holds/{id}/capture` | post a transaction that takes up to the held amount, and release the rest |
| `POST /v1/holds/{id}/void` | release the hold without moving money |
| `GET /v1/transactions?recordedFrom=...&recordedBefore=...` | transactions with their entries, page by page; or `?reference=...` ([ADR-0024](docs/adr/0024-reconciliation-reads-the-ledger-by-settlement-day.md)) |
| `GET /v1/invariants` | run the invariant checks on this tenant's books now |
| `PUT /v1/system-accounts/{type}/{currency}` | the tenant's own account of a type, such as `PSP_CLEARING`; opened if there is none. For our services |

Refusals come back as RFC 9457 problem responses (`insufficient-funds`,
`invalid-transaction`, `invalid-hold`, `hold-not-active`, `currency-mismatch`,
`unknown-account`, `unknown-hold`, `invalid-parts`).

**Retrying.** Use a new key, such as a UUID, for each new request, and the same
key for its retries ([ADR-0015](docs/adr/0015-idempotency-in-the-same-transaction-as-the-work.md)):

| Request | Response |
|---|---|
| same key, same payload | the first response again, marked `Idempotency-Replayed: true`. Refusals are replayed too |
| same key, different payload or path | 422 `idempotency-key-reused` |
| same key while the first request still runs | waits for its response; after 5 seconds, 409 `idempotency-key-in-use` with `Retry-After` |
| no key, or a malformed one | 400 `idempotency-key-required` |

Keys are remembered for at least 7 days.

## Payment API (payment-service, port 8082)

A tenant's application calls it with its own token, and doesn't need `X-Tenant-Id`.
Every `POST` needs an `Idempotency-Key`, unless the table says otherwise. A tenant
may send 50 requests a second, and 100 at once after a quiet time. After that the
answer is `429` with `Retry-After` ([ADR-0032](docs/adr/0032-rate-limits-in-redis.md)).

| Call | What it does |
|---|---|
| `POST /v1/payments` | pay: `{"type": "PAYMENT", "payerAccountId": "...", "payeeAccountId": "...", "amount": 40000, "currency": "INR"}` |
| `GET /v1/payments/recent` | recent payments for this tenant, ordered by ID; use `limit` (1–100) and `before=<nextCursor>` for older pages, and `status=` for one state only ([ADR-0041](docs/adr/0041-recent-payments-for-operators.md)) |
| `GET /v1/payments/{id}` | a payment with its history, and how much of it was refunded or charged back |
| `POST /v1/payments/{id}/refunds` | give back all or part of a merchant payment: `{"amount": 15000, "currency": "INR"}` |
| `POST /v1/payment-addresses` | give an account an address: `{"address": "alice@acme", "accountId": "..."}`. No key needed ([ADR-0033](docs/adr/0033-payment-addresses-lead-to-one-account-forever.md)) |
| `GET /v1/payment-addresses/{id}`, `GET /v1/payment-addresses?accountId=...`, `DELETE /v1/payment-addresses/{id}` | look addresses up, or give one up |
| `POST /v1/collect-requests` | a merchant asks a customer: `{"payeeAccountId": "...", "payerAddress": "alice@acme", "amount": 40000, "currency": "INR"}`, optionally with `reference` and `validForSeconds` ([ADR-0034](docs/adr/0034-collect-requests-are-decided-once.md)) |
| `GET /v1/collect-requests/{id}`, `GET /v1/collect-requests?payerAccountId=...` | a request, or all that a customer still has to answer |
| `POST /v1/collect-requests/{id}/approve` | the customer pays; the answer is the same as for `POST /v1/payments` |
| `POST /v1/collect-requests/{id}/decline` | the customer doesn't. No key needed |
| `PUT /v1/payments/{id}/settlement`, `GET /v1/payments/unresolved`, `GET /v1/payments?pspRef=...` | what the settlement files say about payments, for reconciliation-service only ([ADR-0027](docs/adr/0027-settlement-files-settle-unknown-payments.md)) |
| `POST /psp/webhooks` | for the PSP only; needs a valid signature ([ADR-0022](docs/adr/0022-psp-webhooks-and-chargebacks.md)) |

Types are `TOP_UP`, `P2P`, `PAYMENT` and `PAYOUT`. Leave out the payer if the
money comes from outside, and the payee if it goes there. `payeeAddress` can take
the place of `payeeAccountId`.

- **`201`: finished.** Look at `status`: `COMPLETED`, or `FAILED` or
  `COMPENSATED` with a `failureCode`.
- **`202`: accepted, not finished.** Follow `Location`. `PENDING_PSP` means that
  the PSP can't be reached and the payment waits for it, up to 24 hours.
  `PSP_UNKNOWN` means that the PSP may have executed the payment and we are
  finding out. The money stays reserved until we know
  ([ADR-0006](docs/adr/0006-psp-timeouts-are-unknown-outcomes.md)).
- A retry with the same key gets the first response again. For news, use `GET`
  ([ADR-0023](docs/adr/0023-payment-api-idempotency.md)).

**Break the PSP.** mock-psp (port 8083) misbehaves on request:

```sh
# Executes payments and never answers, and its webhooks get lost:
curl -X PUT localhost:8083/control/behaviour -H 'Content-Type: application/json' \
  -d '{"fault": "TIMEOUT_AFTER", "webhooks": "LOST"}'
curl localhost:8083/control/payments     # what the PSP really executed
curl -X PUT localhost:8083/control/behaviour -H 'Content-Type: application/json' -d '{}'
```

| Field | Values |
|---|---|
| `outcome` | `SUCCEED`, `DECLINE`, `PROCESS_THEN_SUCCEED`, `PROCESS_THEN_DECLINE` (with `processingMillis`) |
| `fault` | `TIMEOUT_BEFORE`, `TIMEOUT_AFTER`, `ERROR_BEFORE`, `ERROR_AFTER`, `DROP_AFTER`; before or after it executed the payment. `faultPercent` and `faultTimes` limit it |
| `statusFault` | the same, for status checks |
| `latencyMillis` | delay before each payment |
| `webhooks` | `DELIVERED`, `LOST`, `DUPLICATED`, `OUT_OF_ORDER`, `CONTRADICTORY` (with `webhookDelayMillis`) |

`POST /control/chargebacks` with `{"paymentId": "..."}` charges a payment back.
The simulator keeps its payments in memory, so a restart forgets them.

## Reconciliation API (reconciliation-service, port 8084)

Every 10 minutes from 06:00 UTC it reconciles all finished days that are missing,
for every tenant with a settlement file. The API is for operators, so all calls need
`X-Tenant-Id` and a token with `tenants:act`. The user in the token goes into the
history of a break. `PUT` calls can be repeated safely, so there are no keys here.

| Call | What it does |
|---|---|
| `PUT /v1/reconciliations/{date}` | reconcile a day now: `202` while it works, `200` once it is done |
| `GET /v1/reconciliations/{date}` | the report: matched items, breaks by reason, sums per currency, payments without an outcome |
| `GET /v1/reconciliations` | the latest days and their status |
| `GET /v1/breaks?status=OPEN&reason=...&date=...` | find breaks, page by page |
| `GET /v1/breaks/{id}` | a break with both sides, what is parked for it, and its history |
| `POST /v1/breaks/{id}/notes` | add a note |
| `PUT /v1/breaks/{id}/resolution` | resolve it: `200` when it is done, `202` if the ledger can't be reached right now |

The reasons are `AMOUNT_MISMATCH`, `CURRENCY_MISMATCH`, `DUPLICATE_IN_PSP`,
`MISSING_IN_PSP`, `MISSING_IN_LEDGER` and `TIMING_DIFF`
([DOMAIN.md §8.2](DOMAIN.md#82-reconciliation)). A resolution has a `note` and an
`action` ([ADR-0026](docs/adr/0026-breaks-are-parked-and-resolved-by-people.md)):

| `action` | For | Also needs |
|---|---|---|
| `MOVE` | an amount that is parked in suspense | `destinations`: per currency an `accountId`, or `writeOff: true` |
| `OFFSET` | two breaks with the same amount the other way round | `otherBreakId` |
| `CORRECT` | nothing parked, but the books are wrong | `debitAccountId`, `creditAccountId`, `amount`, `currency` |
| `ACCEPT` | nothing parked, and the books are right | |

**Plant a mistake.** mock-psp makes a settlement file on demand and puts mistakes
into it. The local stack also lets you reconcile a day that isn't over:

```sh
curl localhost:8083/control/settlements -H 'Content-Type: application/json' \
  -d '{"account": "<tenant id>", "date": "<today, UTC>",
       "discrepancies": [{"reason": "AMOUNT_MISMATCH"}, {"reason": "DUPLICATE_IN_PSP"}]}'
curl -X PUT localhost:8084/v1/reconciliations/<today> -H "Authorization: Bearer $ops" -H 'X-Tenant-Id: <tenant id>'
curl 'localhost:8084/v1/breaks?status=OPEN' -H "Authorization: Bearer $ops" -H 'X-Tenant-Id: <tenant id>'
```

## Webhooks to merchants (notification-service, port 8085)

A tenant's application says where an account wants to hear about its payments. The
webhooks follow [Standard Webhooks](https://www.standardwebhooks.com), so there are
libraries that check the signature
([ADR-0035](docs/adr/0035-signed-webhooks-to-merchants.md)).

| Call | What it does |
|---|---|
| `POST /v1/webhook-endpoints` | register one: `{"accountId": "...", "url": "https://..."}`. The answer has the `secret`, which is never shown again |
| `GET /v1/webhook-endpoints/{id}`, `GET /v1/webhook-endpoints?accountId=...`, `DELETE /v1/webhook-endpoints/{id}` | look endpoints up, or remove one |
| `POST /v1/webhook-endpoints/{id}/secret` | a new secret. For a day, webhooks are signed with the old one too |
| `POST /v1/webhook-endpoints/{id}/enable` | go on after the receiver answered `410 Gone` |
| `GET /v1/webhook-endpoints/{id}/deliveries?status=DEAD` | what was sent (`PENDING`, `DELIVERED` or `DEAD`) and what came back |
| `POST /v1/webhook-endpoints/{id}/deliveries/{id}/send-again` | send one again |

A webhook looks like this. Its headers are `webhook-id`, `webhook-timestamp` and
`webhook-signature`:

```json
{"type": "payment.completed", "timestamp": "2026-12-28T09:30:00Z",
 "data": {"accountId": "...", "role": "PAYEE", "paymentId": "...", "paymentType": "PAYMENT",
          "amount": 40000, "currency": "INR", "reference": "order_1042"}}
```

- The types are `payment.completed`, `payment.failed` and `payment.collect.changed`.
- **Answer with any 2xx within 15 seconds.** After anything else it comes again: ten
  attempts in all, in a little more than three days.
- **The same webhook can come twice, and in any order.** Remember the `webhook-id`s
  you have seen.
- URLs need HTTPS and a public address. To try webhooks out with a server on your own
  machine, set `WEBHOOKS_TO_ANY_TARGET=true` in `infra/compose/.env`, run `make up`,
  and use `http://host.docker.internal:<port>/`.

## Events

Every change in the ledger is announced on the Kafka topic `ledger.events`, as
JSON with the account id as the key:

| Event | When |
|---|---|
| `ledger.account.opened` | an account was opened |
| `ledger.entry.posted` | once per entry of a posted transaction |
| `ledger.hold.changed` | a hold was created, captured, voided or expired |

payment-service announces results on `payment.events`, with the payment id as the
key: `payment.completed` or `payment.failed`, once per payment. Collect requests
give two `payment.collect.changed`, one when the merchant asks and one for the outcome.

- **Nothing gets lost.** An event is written to an `outbox` table in the same
  database transaction as the change, and a relay sends it to Kafka
  ([ADR-0017](docs/adr/0017-transactional-outbox-with-a-polling-relay.md)). If
  Kafka is down, the ledger keeps working and the events follow later.
- **Events can arrive more than once**, for example after a crash. Delivery is
  at-least-once. Consumers record each event's id in an `inbox` table together
  with its effect, so a repeat does nothing
  ([ADR-0019](docs/adr/0019-inbox-retry-topics-and-dead-letters.md)).
- **What an event looks like** is defined by the JSON Schemas in
  [event-schemas](libs/messaging/src/main/resources/event-schemas). A released
  schema never changes; CI checks that
  ([ADR-0018](docs/adr/0018-versioned-event-schemas-in-the-repository.md)).
- **Messages a consumer can't handle** end up in
  `ledger.events-notification-dlt` or `payment.events-notification-dlt`. The runbooks say
  how to [look at them and send them again](docs/runbooks/README.md#kafka).

## Is it working?

Open [Grafana](http://localhost:3000). It starts with the dashboard **overview**: which alerts
are firing, whether we keep [our promises](docs/slo.md), and which service or connection is in
trouble. From there it goes on to **payments**, **ledger and books**, **events and webhooks**, or
everything about **one service**. Every chart says what is normal.

```sh
make traffic                            # light traffic for 5 minutes, so there's something to see
infra/compose/fault-drill.sh start      # breaks something and doesn't say what. Find it!
infra/compose/fault-drill.sh end        # says what it was, and repairs it
```

- **Alerts** come from Prometheus. Each has a [runbook](docs/runbooks/README.md) and a test
  (`make alerts-check`). They are shown, but nobody gets a message.
- **Logs** are JSON, and each line says which tenant, payment and trace it is about
  ([ADR-0036](docs/adr/0036-logs-say-what-they-are-about.md)). Everything about one payment:

  ```sh
  docker compose -f infra/compose/compose.yaml logs --no-log-prefix |
    jq -Rr 'fromjson? | select(.paymentId == "<id>") | [."@timestamp", .service.name, .message] | @tsv'
  ```
- **A trace** shows every step of a payment from the request to the webhook, also through Kafka,
  waiting and crashes ([ADR-0038](docs/adr/0038-one-trace-from-the-request-to-the-webhook.md)). Put
  the payment's id into the field at the top of the dashboard **payments**. Tempo keeps the traces for a
  week, and until `make down` ([ADR-0040](docs/adr/0040-traces-go-to-tempo-and-logs-stay-where-they-are.md)).
- **After some days without `make clean`**, ReconciliationBehind may fire for a tenant of an
  earlier test. mock-psp forgets its payments when it restarts, so that tenant's file never comes.

## Build and test

```sh
./gradlew build    # formatting, static analysis, unit, architecture and integration tests
make domain-check  # replay the DOMAIN.md worked examples
make alerts-check  # test the alert rules, and check that each has a runbook
```

- Integration tests run against real Postgres through Testcontainers, so they
  need Docker. Without Docker they're skipped locally; in CI they always run.
- `e2e-tests` starts the real service jars, breaks the PSP in every way it knows,
  plants mistakes in its settlement files and kills services with `SIGKILL` while
  they work. Then it compares the books.
  The services' logs are in `e2e-tests/build/service-logs`.
- Formatting: `./gradlew spotlessApply` (CI uploads a ready-made patch when it fails).
- A failing property test prints a seed; replay it with
  `./gradlew test -Dproperty.seed=<seed> -Dproperty.tries=1`.
- Benchmark of the posting strategies (needs Docker):
  `./gradlew :services:ledger-service:benchmark`.
- After changing dependencies, refresh the lockfiles with `make lock`.

Windows note: if Gradle can't download from GitHub (connection resets over
IPv6), add `systemProp.java.net.preferIPv4Stack=true` and
`-Djava.net.preferIPv4Stack=true` (in `org.gradle.jvmargs`) to your user-level
`~/.gradle/gradle.properties`. `make` comes with Git for Windows' SDK, MSYS2 or
`choco install make`.

## Stages

| Stage | Scope | Status |
|---|---|---|
| 0 | Domain foundations: DOMAIN.md, first ADRs | done (`v0.0`) |
| 1 | Skeleton: monorepo, Gradle, Compose, Flyway, Testcontainers, ArchUnit, CI | done (`v0.1`) |
| 2 | Ledger core: Money, schema, atomic postings, three overdraft strategies benchmarked | done (`v0.2`) |
| 3 | Idempotency, holds, state machine | done (`v0.3`) |
| 4 | Events: transactional outbox, Kafka, inbox, DLQ | done (`v0.4`) |
| 5 | Payments, mock PSP, saga, Resilience4j, webhooks | done (`v0.5`) |
| 5b | Payment addresses and collect requests (stretch), signed webhooks to merchants | done (`v0.7.1`) |
| 6 | Reconciliation (Spring Batch) | done (`v0.6`) |
| 7 | Security and multi-tenancy: OAuth2 tokens, row-level security, audit log, rate limits | done (`v0.7`) |
| 8 | Observability and SLOs: JSON logs, traces, metrics, dashboards, burn-rate alerts, runbooks | done (`v0.8`) |
| 9 | Ops dashboard (React + TypeScript) | done (`v0.9`) |
| 10 | Performance (k6, hot-account fix) | done (`v0.10`) |
| 11 | AWS deployment (Terraform, ECS, RDS) | |
| 12 | Chaos experiments and postmortems | |
| 13 | Packaging: README, ADRs, runbooks, demo | |

## Measured results

Every number here links to a saved run under `docs/results/`, with the machine
it ran on.

| What | Result | Run |
|---|---|---|
| Posting throughput, 10 hot accounts, ordered row locks (16 workers, 4-vCPU CI runner, Postgres on the same machine) | 1351 transfers/s, p99 80.67 ms | [benchmark](docs/results/stage-2-posting-strategy-benchmark.md) |
| Same, optimistic versions / serializable isolation | 888 / 699 transfers/s | [benchmark](docs/results/stage-2-posting-strategy-benchmark.md) |
| 1,000 parallel transfers across 10 accounts, each strategy | 0 invariant violations | [CI run](docs/results/stage-2-ci.md) |
| 50 concurrent retries of one request, for every kind of write | 1 executed, 49 replayed, 1 distinct response | [CI run](docs/results/stage-3-ci.md) |
| 600 concurrent holds, captures, voids and transfers, each strategy | 0 invariant violations | [CI run](docs/results/stage-3-ci.md) |
| Ledger killed 5 times and its consumer twice with `SIGKILL`, under load | 2,558 wallet entries, 2,558 notifications, 0 lost, 0 doubled (1,004 repeats in Kafka, all ignored) | [local run](docs/results/stage-4-local-run.md) |
| 21 ways for the PSP to misbehave, 24 payments of every type each | every payment finished by itself; PSP, payments and ledger agree each time | [local run](docs/results/stage-5-local-run.md) |
| payment-service killed 4 times and the ledger once with `SIGKILL`, under load | 457 requests, 457 payments, 0 lost, 0 doubled, books match the PSP's | [local run](docs/results/stage-5-local-run.md) |
| 60 mistakes of six kinds planted in the PSP's settlement files for 300 payments | 60 found, each with the right reason, and nothing else reported | [local run](docs/results/stage-6-local-run.md) |
| reconciliation-service killed 8 times with `SIGKILL`, 600 payments with 240 mistakes | 240 found and resolved; 37 postings were in the ledger but not saved at the kills, 0 doubled | [local run](docs/results/stage-6-local-run.md) |
| Every table of the four services with tenant data or Spring Batch's records (34), queried without a tenant condition | never another tenant's rows; writes to them refused or without effect | [local run](docs/results/stage-7-local-run.md) |
| One tenant sends 300 requests at once | 113 answered, 187 refused with `429` | [local run](docs/results/stage-7-local-run.md) |
| 8 approvals, 8 declines and the expiry job hit one collect request at once, 40 times; in 26 of them its time also runs out | exactly one outcome each time (4 approved, 16 declined, 20 expired), a payment only when approved | [local run](docs/results/stage-5b-local-run.md) |
| notification-service killed 4 times with `SIGKILL` while merchants' servers fail | 240 payments, every one reached its merchant; 11 webhooks came twice, with the same id and body | [local run](docs/results/stage-5b-local-run.md) |
| 13 faults injected at random, one at a time, and one round without any; diagnosed from the dashboards alone | 14 of 14 right, 13 of them blind; 1 min 17 s to 1 min 52 s after the fault, 7 min to be sure that there was none | [local run](docs/results/stage-8-local-run.md) |
| Queue for credits in ledger-service, tried and removed; 32 runs of 20 s in turns | no more payments get through, and those to a busy merchant take longer (p95 419 ms instead of 304 ms). Requests that have nothing to do with the busy account get much faster (p95 about 25 ms instead of 240 to 352 ms) | [k6 runs](docs/results/stage-10-local-run.md#the-queue-for-credits-compared-in-turns) |
| A busy merchant with one balance or eight; 48 runs of 20 s in turns | straight to the ledger, 722 postings a second instead of 288 (medians), better in every run. Payments through payment-service get no faster that we can see, so it is off until asked for | [k6 runs](docs/results/stage-10-local-run.md#the-second-time-on-battery-throughout) |
| The same runs with one balance, at a fixed rate of 10 to 12 payments a second | p95 565 ms under steady load (48 to 6,803), 430 ms with 10% duplicate requests, 456 ms when the PSP takes 200 ms longer; no errors, none of the 92 duplicates was booked twice, and 57 requests were left out in the slowest run | [k6 runs](docs/results/stage-10-local-run.md#the-second-time-on-battery-throughout) |
| Posting throughput after adding the outbox | roughly 10 to 15% lower; noisy laptop, relay not running | [benchmark](docs/results/stage-4-outbox-cost.md) |
| Posting throughput after adding tenant isolation | probably 15 to 20% lower; a first hint from a series cut short, on a warm laptop | [benchmark](docs/results/stage-7-isolation-cost.md) |

The benchmark ranks the strategies against each other ([ADR-0014](docs/adr/0014-ordered-row-locks-prevent-overdrafts.md));
it is not a production capacity figure. Acceptance evidence so far:

- Stage 0: [domain-check run](docs/results/stage-0-domain-check.md)
- Stage 1: [CI run](docs/results/stage-1-ci.md)
- Stage 2: [CI run](docs/results/stage-2-ci.md) and
  [posting strategy benchmark](docs/results/stage-2-posting-strategy-benchmark.md)
- Stage 3: [CI run](docs/results/stage-3-ci.md) and
  [local run](docs/results/stage-3-local-run.md)
- Stage 4: [CI run](docs/results/stage-4-ci.md),
  [local run](docs/results/stage-4-local-run.md) and
  [cost of the outbox](docs/results/stage-4-outbox-cost.md)
- Stage 5: [CI run](docs/results/stage-5-ci.md) and
  [local run](docs/results/stage-5-local-run.md)
- Stage 5b: [CI run](docs/results/stage-5b-ci.md) and [local run](docs/results/stage-5b-local-run.md)
- Stage 6: [CI run](docs/results/stage-6-ci.md) and
  [local run](docs/results/stage-6-local-run.md)
- Stage 7: [CI run](docs/results/stage-7-ci.md),
  [local run](docs/results/stage-7-local-run.md) and
  [cost of tenant isolation](docs/results/stage-7-isolation-cost.md)
- Stage 8: [CI run](docs/results/stage-8-ci.md) and
  [local run](docs/results/stage-8-local-run.md) with the fault drill
- Stage 9: [CI run](docs/results/stage-9-ci.md) and
  [local run](docs/results/stage-9-local-run.md)
- Stage 10: [CI run](docs/results/stage-10-ci.md) and
  [local runs](docs/results/stage-10-local-run.md)

## Repository layout

```text
build-logic/   shared Gradle convention plugins
libs/          common (plain Java, shared), messaging (outbox, inbox, event schemas),
               tenancy (row-level security), security (tokens, audit log),
               observability (traces, and the settings for logs and metrics),
               test-support (Testcontainers, ArchUnit rules, a token issuer, a webhook receiver)
services/      ledger-service, payment-service, mock-psp,
               reconciliation-service, notification-service
e2e-tests/     failure and crash tests against the real service jars
infra/         compose (local stack, dashboards, alerts, traces), docker (service image)
docs/          adr, results, runbooks (later: postmortems, diagrams)
tools/         domain-check, check-event-schemas.sh, check-alerts.sh
web/           ops-dashboard (React)
load-tests/    k6 profiles, and a script that compares two versions in turns
chaos/, infra/terraform   arrive in later stages
```
