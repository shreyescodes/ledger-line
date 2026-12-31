# ADR-0043: Operator telemetry and demo controls use server-side allowlists

- **Status:** Accepted
- **Date:** 2026-12-31
- **Stage:** 9

Prometheus contains deployment-wide data. Payment-service exposes a fixed
query for breaker state, the PSP retry queue, consumer lag, and scheduled
ledger verification. It requires an operator with `ops:monitor`. The
browser labels these figures as deployment-wide. The separate “Verify now”
action runs the existing ledger check for the selected tenant. Missing or
non-finite measurements give an unavailable reading rather than a zero.
The queue is the set of payments explicitly parked in `PENDING_PSP`. Consumer
lag uses the maximum report from the consumer's replicas so it doesn't count
a shared consumer group twice.

The chaos panel sends typed simulator options through payment-service to
the configured mock PSP. It requires a tenant-acting operator with
`ops:chaos` and explicit server configuration. The raw simulator control
API starts disabled outside Compose and tests. Local Compose still binds
that control API to loopback for the existing smoke tools. The switch
changes one simulator and therefore affects every tenant using it. Production
configuration must keep both demo switches off and keep the raw control
API out of any public proxy.

The idempotency tester sends concurrent requests with one key. To declare
one effect verified, every answer must identify the same payment, exactly
one answer must be original, the saga must complete, and the ledger must
return exactly one transaction for that payment's reference, matching its
stored transaction ID. A timeout or a failed payment leaves the proof
inconclusive and the UI shows the individual HTTP responses.
