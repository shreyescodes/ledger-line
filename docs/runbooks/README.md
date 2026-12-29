# Runbooks

What to do when an alert fires. Each alert has one, and `tools/check-alerts.sh` makes sure of it.

**Start with the dashboard [overview](http://localhost:3000/d/ledgerline-overview)** (port as in
`infra/compose/.env`). It lists the alerts that are firing, and says what works and what
doesn't. Names in **bold** in the runbooks are dashboards, names in *italics* are charts.

If several alerts fire, begin with the cause that lies deepest: the database, then Kafka, then
the ledger, then payment-service. Most of the others follow from it.

| Alert | Runbook | Urgency |
|---|---|---|
| SloBurnsFast, SloBurns, SloBurnsSlowly | one for each SLO: [slo-payment-api-available](slo-payment-api-available.md), [slo-payment-api-fast](slo-payment-api-fast.md), [slo-payments-settled](slo-payments-settled.md), [slo-events-delivered](slo-events-delivered.md) | page, page, ticket |
| ServiceDown | [service-down](service-down.md) | page |
| LedgerInvariantViolated | [ledger-invariant-violated](ledger-invariant-violated.md) | page |
| PaymentsStuck | [payments-stuck](payments-stuck.md) | page |
| OutboxStuck | [outbox-stuck](outbox-stuck.md) | page |
| ConsumerStuck | [consumer-stuck](consumer-stuck.md) | page |
| LedgerNotVerified | [ledger-not-verified](ledger-not-verified.md) | ticket |
| PaymentsWithoutOutcome | [payments-without-outcome](payments-without-outcome.md) | ticket |
| PaymentIncidentOpen | [payment-incident-open](payment-incident-open.md) | ticket |
| PspNotAnswering | [psp-not-answering](psp-not-answering.md) | ticket |
| EventsDead | [events-dead](events-dead.md) | ticket |
| WebhooksDead | [webhooks-dead](webhooks-dead.md) | ticket |
| RateLimitsOff | [rate-limits-off](rate-limits-off.md) | ticket |
| ReconciliationBehind | [reconciliation-behind](reconciliation-behind.md) | ticket |
| ReconciliationBreaksOld | [reconciliation-breaks-old](reconciliation-breaks-old.md) | ticket |
| DatabaseConnectionsUsedUp | [database-connections-used-up](database-connections-used-up.md) | ticket |
| FiguresUnknown | [figures-unknown](figures-unknown.md) | ticket |

**Page**: somebody has to act now, day or night. **Ticket**: on the next working day.

The commands below are for the local stack. Run them in the root of the repository, with

```sh
dc() { docker compose -f infra/compose/compose.yaml "$@"; }
```

## Logs

Every line is JSON and says which tenant, payment and trace it belongs to
([ADR-0036](../adr/0036-logs-say-what-they-are-about.md)). `fromjson?` skips the few lines that
the JVM itself writes.

```sh
# Warnings and errors of a service
dc logs --no-log-prefix --since 30m payment-service |
  jq -Rr 'fromjson? | select(.log.level != "INFO") | [."@timestamp", .log.level, .paymentId, .message] | @tsv'

# Everything about a payment, from all services, in order
dc logs --no-log-prefix --since 24h |
  jq -Rr 'fromjson? | select(.paymentId == "<id>") | [."@timestamp", .service.name, .message] | @tsv' | sort

# The same for a traceId
dc logs --no-log-prefix --since 24h |
  jq -Rr 'fromjson? | select(.traceId == "<id>") | [."@timestamp", .service.name, .message] | @tsv' | sort
```

## Traces

A trace shows every step of one payment, in all services, and how long each took. The gaps are where
it waited. In Grafana:

- by the payment's id: **payments** → *What happened to this payment*
- the slow and failed ones of a service: **one service** → *Slow or failed requests, one by one*
- by the `traceId` of a log line: Explore → Tempo, and paste it

There are none from the time when Tempo was down ([ADR-0040](../adr/0040-traces-go-to-tempo-and-logs-stay-where-they-are.md)).

## Database

`dc exec postgres psql -U postgres -d <ledger, payment, notification or reconciliation>`

```sql
-- Slow queries and locks: what runs, for how long, and who holds it up
SELECT pid, usename, state, wait_event_type, now() - xact_start AS open_for,
       pg_blocking_pids(pid) AS blocked_by, left(query, 80) AS query
FROM pg_stat_activity WHERE datname = current_database() AND xact_start IS NOT NULL ORDER BY xact_start;

-- payment: unfinished payments
SELECT id, tenant_id, type, state, state_since, attempts, next_attempt_at, escalated_at
FROM payment WHERE state NOT IN ('COMPLETED', 'FAILED', 'COMPENSATED') ORDER BY created_at LIMIT 20;

-- payment: the history of one payment
SELECT occurred_at, from_state, to_state, cause FROM payment_transition
WHERE payment_id = '<id>' ORDER BY seq;

-- payment: open incidents. The subject is the payment
SELECT id, kind, subject, detail, opened_at FROM incident WHERE resolved_at IS NULL ORDER BY opened_at;

-- notification: webhooks that were given up
SELECT d.id, e.url, d.event_type, d.attempts, d.last_answer, d.state_since
FROM webhook_delivery d JOIN webhook_endpoint e ON e.id = d.endpoint_id
WHERE d.state = 'DEAD' ORDER BY d.state_since DESC LIMIT 20;

-- reconciliation: days that aren't reconciled, and each tenant's last day
SELECT tenant_id, max(day) AS last_day, min(day) FILTER (WHERE state <> 'COMPLETED') AS first_open,
       max(failure) FILTER (WHERE state = 'FAILED') AS failure
FROM settlement_day GROUP BY tenant_id ORDER BY last_day;
```

## Kafka

```sh
# Consumer groups: who has which partition, and how far behind it is.
# The other group is notification-webhooks.
dc exec kafka /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server localhost:9092 \
  --describe --group notification-service

# Dead letters, with the reason in the headers. The other topic is payment.events-notification-dlt.
dc exec kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 \
  --topic ledger.events-notification-dlt --from-beginning --timeout-ms 5000 \
  --formatter-property print.key=true --formatter-property print.headers=true

# Send dead letters again, once the reason is gone. It sends all of them. That's safe, because the
# inbox ignores the ones that were already handled.
dc exec kafka bash -c '/opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 \
    --topic ledger.events-notification-dlt --from-beginning --timeout-ms 5000 \
    --formatter-property print.key=true --formatter-property key.separator="|" 2>/dev/null |
  /opt/kafka/bin/kafka-console-producer.sh --bootstrap-server localhost:9092 --topic ledger.events \
    --reader-property parse.key=true --reader-property key.separator="|"'
```
