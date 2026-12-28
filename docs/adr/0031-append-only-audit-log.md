# ADR-0031: Every change through an API leaves an entry in an append-only audit log

- **Status:** Accepted
- **Date:** 2026-12-28
- **Stage:** 7

## Context

Now that tokens say who calls ([ADR-0030](0030-tokens-name-the-tenant.md)), we can
write down who did what. The ledger already shows what happened to the money, and
a payment has its history, but neither says who asked for it. The people we want
to keep an eye on include our own operators, so the record must not depend on
their goodwill.

## Decision

1. **ledger-, payment- and reconciliation-service each have a table `audit_log`**:
   when, who (the token's `sub`), their name, the client application, the request
   (such as `POST /v1/holds/{holdId}/capture`), and what was changed.
2. **An entry is written in the transaction of the change.** There is never one
   without the other. Outside a transaction, writing one fails.
3. **Only changes are recorded.** A retry that gets the saved answer, a refused
   request and a read leave no entry.
4. **It can only grow.** The service may insert and nothing else, not even read.
   Triggers refuse UPDATE, DELETE and TRUNCATE for everybody, the owner included.
5. **The code that makes a change only says what it changed.** `JdbcAuditTrail`
   takes the rest from the request, so nobody can forget the actor or make one up.
6. **Refused access isn't in this table.** It is counted in the metric
   `api.refused` and logged. Otherwise anyone without a token could fill our
   database.

## Alternatives considered

- **One audit service, fed through Kafka.** One place to search, and out of reach
  of the services. That is where this should go in a larger company. It needs a
  fifth service and an outbox in each of the others, for entries that nobody here
  reads yet.
- **A filter that records every request.** It can't miss an endpoint. But it
  doesn't know whether anything changed, or what, and it writes outside the
  transaction of the change.
- **Database triggers on every table.** They see each changed row, but not who
  asked for it or why.
- **The access log.** It gets lost or rotated, and it isn't tied to the change.

## Consequences

- **Each change costs one more insert.** The ledger benchmark doesn't include it,
  because it calls the application without HTTP.
- A new endpoint that changes something must call `AuditTrail`. In ledger-service
  the common code for idempotent requests does, so there it can't be forgotten.
  Elsewhere a review has to notice.
- Two requests aren't recorded: opening a system account, where whoever asks first
  gets the only one there can be, and asking for a reconciliation, which the
  schedule does anyway.
- What a job does without being asked, such as releasing an expired hold, isn't
  recorded here. It is in the history of the payment or the ledger.
- **A database administrator can switch the triggers off.** Against that only a
  copy outside their reach helps.
- Nothing deletes old entries. They hold names of people, so a real company would
  need a retention period.
