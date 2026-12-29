# ADR-0040: Traces go to Tempo, and logs stay where they are

- **Status:** Accepted
- **Date:** 2026-12-29
- **Stage:** 8

## Context

The services record traces ([ADR-0038](0038-one-trace-from-the-request-to-the-webhook.md)), but a
trace that nobody can look at is of no use. Metrics say that something is slow, and a trace says
where the time of one payment went. The local stack already has eleven containers and has to run on a
laptop.

## Decision

1. **Grafana Tempo stores the traces,** as one process with its files in the container. Our four
   services send to it directly (OTLP over HTTP), and Grafana shows them. mock-psp doesn't send
   any, because it plays somebody else's system.
2. **Two tables lead to them:** in the dashboard of a service its slow and failed requests, and in
   the dashboard about payments the trace of one payment, by its id.
3. **Nothing depends on Tempo.** The services send in the background. If it's away, they drop
   spans and log it, and payments go on.
4. **Traces are kept for a week,** and like Prometheus' numbers only until `make down`.
5. **Logs stay in Docker.** Every line has the `traceId`, and `jq` finds the lines of a payment or a
   trace ([runbooks](../runbooks/README.md#logs)).

## Alternatives considered

- **Also Loki for logs, and Alloy to collect them.** One could click from a trace to its log lines.
  That's worth it with several machines, where `docker compose logs` ends. Here it would be two more
  containers for something that one command does.
- **Jaeger.** It does the same job with a user interface of its own. With Tempo, metrics and traces
  are in one place.
- **An OpenTelemetry Collector in between.** It could sample, filter and buffer. With four services
  and every trace kept, there's nothing for it to do yet.
- **Metrics made from traces** (Tempo's metrics generator). We have our own, which also count what is
  waiting. A trace only knows what was done.

## Consequences

- One more container: 78 MiB of memory with light traffic
  ([local run](../results/stage-8-local-run.md#traces)).
- **The status `error` of a span isn't what we call failed.** Refusals by the ledger have it, such as
  too little money, and a 5xx from the PSP doesn't. The table looks at `outcome` instead, as the
  metrics do.
- The tables find a payment that waited, but not *because* it waited: no single step of it was slow.
  Those are in the charts about unfinished payments.
- A new trace takes some seconds until it can be found.
- While Tempo is away, traces are lost. No alert says so, because nobody has to act on it.
