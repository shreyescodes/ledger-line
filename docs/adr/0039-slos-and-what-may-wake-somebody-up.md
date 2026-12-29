# ADR-0039: Promises to users decide what may wake somebody up

- **Status:** Accepted
- **Date:** 2026-12-29
- **Stage:** 8

## Context

There are about a hundred numbers now, and an alert on each of them would soon be ignored. An
alert has to mean that a person must do something. On the other hand, some faults hurt nobody at
first and get expensive later, and wrong books are never acceptable.

## Decision

1. **Four SLOs,** each from the view of somebody who depends on us: the API answers, it answers
   in time, payments get a result, events arrive ([docs/slo.md](../slo.md)).
2. **The objectives follow from the design, not from a measurement.** A request waits up to 2 s
   for its payment, so an answer may take 2.5 s. An outage of the PSP isn't our fault, but it
   counts: the customer doesn't care. They are a start. Real traffic will show whether they fit.
3. **Alerts on the burn rate, with a long and a short window,** at the levels that Google's
   [SRE workbook](https://sre.google/workbook/alerting-on-slos/) recommends. A rule works for all
   SLOs, so a new SLO is three lines that say what counts.
4. **At least five bad events** have to be behind such an alert. The workbook warns that with
   little traffic a single failure can page.
5. **Alerts on causes only where the SLOs are blind:** work that hangs, services that are gone,
   the books, and things that need a person but no hurry. Pages are kept for what can't wait.
6. **"Unknown" has an alert of its own.** Gauges are NaN while they can't be read (ADR-0037), and
   NaN is never above a threshold. `FiguresUnknown` says that other alerts can't speak.
7. **Rules, tests, dashboards and runbooks are files in this repository.** A check makes sure that
   every alert has a test in which it fires, and a runbook.

## Alternatives considered

- **Alerts on fixed error rates** ("more than 1% for 5 minutes"). Easy, but they page for a
  short problem that nobody noticed, and miss a small one that goes on for days.
- **Generated rules** (Sloth, Pyrra). They write the same rules from a short file. For four SLOs
  that is one more tool, and here the point is to understand them.
- **Alerts in Grafana.** Prometheus' own can be tested with `promtool`, without a running stack.
- **An Alertmanager in the local stack.** It would send messages to nobody. The rules are ready
  for one.

## Consequences

- **What we measure at our own door misses what doesn't reach it.** A merchant who can't connect
  counts as nothing. `ServiceDown` covers a part of that. A probe from outside would do better.
- **The first failure of a new kind can be lost.** Prometheus sees growth between two scrapes, and
  a series that starts at 1 hasn't grown. Our own counters start at 0, but HTTP requests get
  a new series for each new status. Whatever goes on for longer than 15 s is counted.
- **Few alerts, but some overlap.** When Postgres is down, several fire. The runbooks say where to
  begin.
- The rules record eight numbers per SLO, and Prometheus keeps them for 35 days.
- Nobody knows yet whether the thresholds are right. The
  [fault drill](../results/stage-8-local-run.md) is the first evidence.
