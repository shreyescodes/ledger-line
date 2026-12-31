# ADR-0036: Containers log JSON, and every line says which tenant and payment it is about

- **Status:** Accepted
- **Date:** 2026-12-28
- **Stage:** 8

## Context

One payment passes through several services, threads and jobs. To find out what happened
to it, somebody has to collect the lines about it from all of them. So far a line named
the payment only if whoever wrote it had thought of that, and lines of libraries never did.

## Decision

1. **The scope adds the ids, not the log statement.** `LogContext` puts them into SLF4J's
   MDC for the length of a block, and every line written in it gets them, also from
   libraries. `TenantScope` sets `tenantId` itself. All work for a tenant already has to
   run in that scope, so it can't be forgotten.
2. **`paymentId`, `eventId` and `webhookId` are set where work on one begins:** when a
   payment, a chargeback or a webhook is taken up, and when an event is handled.
3. **Containers log JSON, one object per line,** in the Elastic Common Schema. Spring Boot
   can do that by itself. The Dockerfile switches it on, so tests and local runs without a
   container stay readable.
4. **Only opaque ids.** No names, addresses, amounts or tokens. Logs are read by more people
   than the database.
5. **What is the same for all services is in one file,** `observability.yaml` in
   `libs/observability`. It wins over a service's own settings.

## Alternatives considered

- **Naming the ids in every log statement.** It is easy to forget, and impossible for the
  lines of libraries.
- **An appender that writes JSON, such as logstash-logback-encoder.** It can do more, but it
  is another dependency for something the framework already does.
- **JSON everywhere.** Nobody wants to read that in a terminal while a test runs.

## Consequences

- MDC belongs to a thread. Work that is given to another thread has to open its scope there
  again, as it already does for the tenant.
- `docker compose logs` is harder to read now. `jq` helps:
  `docker compose logs --no-log-prefix payment-service | jq -c 'select(.paymentId == "...")'`.
- Lines from the JVM itself, for example when it runs out of memory, aren't JSON.
- Proven by `JsonLogsTest` and `LogContextTest`.
