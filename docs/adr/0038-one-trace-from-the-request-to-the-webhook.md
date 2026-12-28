# ADR-0038: A trace is saved with the work, so it survives waiting and crashes

- **Status:** Proposed
- **Date:** 2026-12-29
- **Stage:** 8

## Context

A trace shows what one request caused, in all services. Libraries carry it from one thread
to the next call by themselves, as long as it's the same thread. Here, most of what a payment
needs doesn't happen in the thread of its request: a worker talks to the ledger and the PSP,
a relay reads the event from the outbox, a payment waits an hour for a PSP that is down, and
another instance takes over after a crash. The trace would end at each of these points, and
those are the ones we want to look at.

## Decision

1. **The trace is stored in the database, next to the work:** a column `traceparent` (the W3C
   format) in `outbox`, `payment` and `webhook_delivery`. Whoever takes the work up again
   goes on with that trace. Application code only sees the small port `Traces`.
2. **Events carry it in a Kafka header,** put there by the relay from the outbox row. So the
   chain is: request → payment → ledger → outbox → Kafka → notification → webhook attempts.
3. **Other threads get it handed over** (`HandOver`), together with the ids for the log lines,
   but never the tenant. A thread still has to say itself for which tenant it works.
4. **Spans have the same ids as log lines.** A trace can be found by its payment, and every
   log line has the `traceId`.
5. **Our traces end at our own borders.** Merchants don't get our trace ids in webhooks. The
   PSP gets them, and may ignore them. Its webhooks start a trace of their own, as a real
   PSP's would, but the work they cause belongs to the payment's trace.
6. **Noise is left out:** health checks, Prometheus, Spring Security's steps, and jobs that
   look for work several times a second.
7. **Every trace is kept,** so that each `traceId` in a log leads somewhere. That is a
   setting, and a system with real traffic would keep a sample.

## Alternatives considered

- **The OpenTelemetry Java agent.** It needs no code and also shows every SQL statement. But
  it can't know that a row in our table continues a trace, which is the hard part here. It
  also rewrites classes at startup, and its versions have to keep up with everything we use.
- **Links between separate traces.** This is what OpenTelemetry suggests for work that is
  done in batches. Here every piece of work belongs to one payment, and one trace is easier
  to read than five that point at each other.
- **Turning on the tracing of `KafkaTemplate`.** It would start the trace in the relay, which
  knows nothing about the request.

## Consequences

- A trace can be long: a payment that waits for a day has a gap of a day in it. That gap is
  what we want to see.
- One more column per payment, event and webhook, of 55 characters. Stage 10 measures it.
- Whoever calls us can send a `traceparent`, and we go on with it. It gives no access to
  anything, but a caller could mix up our traces. An API gateway in front of the services
  would drop it.
- SQL statements aren't in the traces. How long requests wait for a connection is a metric.
- Proven by `TracesTest`, `PaymentTracesIntegrationTest`, `WebhookDeliveryIntegrationTest`,
  `OutboxRelayIntegrationTest` and `ReconciliationMetricsIntegrationTest`. Each of them fails
  if its link is taken out.
