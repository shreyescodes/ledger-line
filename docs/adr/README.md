# Architecture decision records

How we record decisions: [ADR-0001](0001-record-architecture-decisions.md).
New ADRs start from [template.md](template.md).

| ADR | Decision | Status | Stage |
|---|---|---|---|
| [0001](0001-record-architecture-decisions.md) | Record architecture decisions as ADRs | Accepted | 0 |
| [0002](0002-money-as-integer-minor-units.md) | Represent money as integer minor units | Accepted | 0 |
| [0003](0003-chart-of-accounts-and-sign-convention.md) | Chart of accounts and debit/credit sign convention | Accepted | 0 |
| [0004](0004-holds-as-reservations.md) | Model holds as reservations, not ledger entries | Accepted | 0 |
| [0005](0005-payment-flow-model.md) | Route every customer and merchant payment through the PSP | Accepted | 0 |
| [0006](0006-psp-timeouts-are-unknown-outcomes.md) | Treat PSP timeouts as unknown outcomes | Accepted | 0 |
| [0007](0007-gradle-build-and-dependency-management.md) | Gradle multi-module build with convention plugins and locked dependencies | Accepted | 1 |
| [0008](0008-service-structure-and-architecture-rules.md) | Hexagonal service structure enforced by ArchUnit | Accepted | 1 |
| [0009](0009-database-per-service.md) | One database per service, migrated by its owner | Accepted | 1 |
| [0010](0010-ci-pipeline-and-supply-chain.md) | CI pipeline and supply-chain checks | Accepted | 1 |
| [0011](0011-time-ordered-uuidv7-ids.md) | Time-ordered UUIDv7 ids, made by the application | Accepted | 2 |
| [0012](0012-plain-sql-with-jdbcclient-on-the-hot-path.md) | Plain SQL with Spring's JdbcClient for the ledger | Accepted | 2 |
| [0013](0013-ledger-schema-and-database-enforced-invariants.md) | Ledger schema, and invariants the database enforces itself | Accepted | 2 |
| [0014](0014-ordered-row-locks-prevent-overdrafts.md) | Ordered row locks prevent overdrafts | Accepted | 2 |
| [0015](0015-idempotency-in-the-same-transaction-as-the-work.md) | Idempotency keys commit in the same transaction as the work | Accepted | 3 |
| [0016](0016-holds-on-the-balance-row.md) | Holds live on the balance row and take the hold lock first | Accepted | 3 |
| [0017](0017-transactional-outbox-with-a-polling-relay.md) | Events leave through an outbox table and a polling relay | Accepted | 4 |
| [0018](0018-versioned-event-schemas-in-the-repository.md) | Event schemas are versioned files in the repository | Accepted | 4 |
| [0019](0019-inbox-retry-topics-and-dead-letters.md) | Consumers use an inbox, retry topics and a dead-letter topic | Accepted | 4 |
| [0020](0020-persisted-payment-saga.md) | A payment is a saved state machine that any worker can resume | Accepted | 5 |
| [0021](0021-calling-an-unreliable-psp.md) | Calls to the PSP go through a bulkhead, retries, a breaker and a time limit | Accepted | 5 |
| [0022](0022-psp-webhooks-and-chargebacks.md) | Webhooks are checked, saved once, and worked on afterwards | Accepted | 5 |
| [0023](0023-payment-api-idempotency.md) | The payment API saves the key with the payment and the response later | Accepted | 5 |
| [0024](0024-reconciliation-reads-the-ledger-by-settlement-day.md) | Reconciliation reads the ledger over HTTP, by the day it recorded | Accepted | 6 |
| [0025](0025-reconciliation-as-a-restartable-batch-job.md) | Reconciliation is one restartable batch job per tenant and day | Accepted | 6 |
| [0026](0026-breaks-are-parked-and-resolved-by-people.md) | Breaks are parked in suspense at once, and resolved by people | Accepted | 6 |
| [0027](0027-settlement-files-settle-unknown-payments.md) | The settlement file decides about payments without an outcome | Accepted | 6 |
| [0028](0028-postgres-keeps-tenants-apart.md) | Postgres keeps tenants apart with row-level security | Accepted | 7 |
| [0029](0029-three-database-roles-per-service.md) | Three database roles per service | Accepted | 7 |
| [0030](0030-tokens-name-the-tenant.md) | Access tokens say who calls, what they may do, and for which tenant | Accepted | 7 |
| [0031](0031-append-only-audit-log.md) | Every change through an API leaves an entry in an append-only audit log | Accepted | 7 |
| [0032](0032-rate-limits-in-redis.md) | Each tenant has a token bucket in Redis, and payments go on without it | Accepted | 7 |
| [0033](0033-payment-addresses-lead-to-one-account-forever.md) | A payment address leads to one account forever, and only payment-service knows it | Accepted | 5b |
| [0034](0034-collect-requests-are-decided-once.md) | Merchants ask, customers decide once, and approving creates the payment | Accepted | 5b |
| [0035](0035-signed-webhooks-to-merchants.md) | Webhooks to merchants are queued with the event, signed, and sent until they arrive | Accepted | 5b |
| [0036](0036-logs-say-what-they-are-about.md) | Containers log JSON, and every line says which tenant and payment it is about | Accepted | 8 |
| [0037](0037-metrics-that-stay-true-during-a-fault.md) | Metrics are chosen so that they stay true during a fault | Accepted | 8 |
| [0038](0038-one-trace-from-the-request-to-the-webhook.md) | A trace is saved with the work, so it survives waiting and crashes | Accepted | 8 |
| [0039](0039-slos-and-what-may-wake-somebody-up.md) | Promises to users decide what may wake somebody up | Accepted | 8 |
| [0040](0040-traces-go-to-tempo-and-logs-stay-where-they-are.md) | Traces go to Tempo, and logs stay where they are | Accepted | 8 |
| [0041](0041-recent-payments-for-operators.md) | Recent payments use tenant-scoped cursor pages | Accepted | 9 |
| [0042](0042-dashboard-sessions-and-live-updates.md) | Browser operator login and payment snapshots | Accepted | 9 |
| [0043](0043-operator-telemetry-and-demo-controls.md) | Operator telemetry and demo controls use server-side allowlists | Accepted | 9 |
| [0044](0044-queue-contending-credits-before-the-database.md) | No queue for credits in front of the database | Rejected | 10 |
| [0045](0045-a-dashboard-role-that-only-looks.md) | A dashboard role that may only look | Accepted | 9 |
| [0046](0046-real-answers-checked-against-the-dashboards-contract.md) | The services' real answers are checked against the dashboard's contract | Accepted | 9 |
| [0047](0047-the-account-for-fees-has-several-balances.md) | The account for fees can have several balances | Accepted | 10 |
| [0048](0048-a-busy-merchant-can-have-several-balances.md) | A busy merchant can have several balances | Accepted | 10 |
| [0049](0049-pools-indexes-and-entries-stay-as-they-are.md) | Connection pools, indexes and the table of entries stay as they are | Accepted | 10 |
