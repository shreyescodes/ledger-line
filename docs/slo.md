# What we promise, and how we know

A service level objective (SLO) says how good is good enough, seen by those who depend on us.
The rest is the **error budget**: what may go wrong in 30 days without anybody having to
justify themselves. The reasons for the numbers are in
[ADR-0039](adr/0039-slos-and-what-may-wake-somebody-up.md).

| SLO | Promise | Good means | Objective | Budget at 1 million a month |
|---|---|---|---|---|
| `payment-api-available` | Merchants get an answer | payment-service answers with anything but 5xx | 99.9% | 1,000 requests |
| `payment-api-fast` | ... and in time | the answer takes at most 2.5 s | 99% | 10,000 requests |
| `payments-settled` | A payment gets its result | completed, declined or refused within a minute, and not given up because of the PSP | 99% | 10,000 payments |
| `events-delivered` | The world hears about it | an event has its effect in notification-service within 10 s | 99% | 10,000 events |

**The books are not an SLO.** There is no budget for wrong books: a single violated invariant is
an emergency.

## When somebody gets called

An alert looks at how fast the budget is used up, not at how many errors there are. At a burn
rate of 1, it lasts exactly 30 days.

| Alert | Burn rate | Over | Budget gone by then | Then |
|---|---|---|---|---|
| `SloBurnsFast` | 14.4 | 1 hour, and still in the last 5 minutes | 2% | page |
| `SloBurns` | 6 | 6 hours, and still in the last 30 minutes | 5% | page |
| `SloBurnsSlowly` | 1 | 3 days, and still in the last 6 hours | 10% | ticket |

- The short window ends the alert soon after the problem ends.
- At least 5 bad events have to be behind an alert. In a quiet night one failed request would
  otherwise be a disaster in percent.

## What the SLOs can't see

An SLO counts what has happened. Work that hangs hasn't happened yet, and a service that is gone
counts nothing at all. So there are alerts on causes as well: `ServiceDown`, `PaymentsStuck`,
`OutboxStuck`, `ConsumerStuck` and [others](runbooks/README.md). Only those page that somebody
has to act on at once.

## Where it is

- Rules: [slo.yml](../infra/compose/prometheus/rules/slo.yml) and
  [causes.yml](../infra/compose/prometheus/rules/causes.yml), with
  [tests](../infra/compose/prometheus/tests). `tools/check-alerts.sh` runs them.
- Dashboard: **overview**, *Do we keep our promises?*
- [Runbooks](runbooks/README.md), one per alert.

**Nobody gets a message yet.** Prometheus works out the alerts, and Grafana shows them. Sending
them to a phone takes an Alertmanager and somebody on call.
