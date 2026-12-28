# Stage 7 acceptance run: local

Evidence for the Stage 7 criterion "a test proves tenant A can never read tenant B's
data even through a deliberately buggy query". Excerpts are copied from the test
reports and command output, trimmed but not edited. This is a correctness run, not a
performance measurement. What isolation costs is in
[stage-7-isolation-cost.md](stage-7-isolation-cost.md).

## Run

- Commit: `661f378b517383e0a16e1ca4bb6c6c01bc4dde18` (`stage-7-security`)
- Command: `./gradlew build --rerun-tasks --continue --max-workers=4`
- Started: 2026-12-28T15:49:46Z, finished: 2026-12-28T15:57:00Z (UTC)
- Result: **BUILD SUCCESSFUL in 7m 13s**
- 81 test classes, 832 tests, 0 skipped, 0 failures, 0 errors

## Environment

```text
Apple M5, 10 cores, 16 GiB; macOS 27.3.1
Docker 29.10.1 (arm64): 10 CPUs, 7.7 GiB
PostgreSQL 18.6, redis:8.10.3-alpine, apache/kafka:4.4.0, Keycloak 26.8.2 (smoke test only)
```

## Acceptance: a buggy query finds only the caller's rows

**Over HTTP.** `BuggyQueryIntegrationTest` adds two endpoints to the running ledger
that contain the usual mistakes, and calls them with real tokens of two tenants:

| Mistake | As the database's owner | With tenant A's token |
|---|---|---|
| `SELECT id FROM account`, no tenant at all | the accounts of A and B | A's account only |
| `... WHERE tenant_id = ?` with B's id taken from the URL | | nothing |

**In every table.** `TenantIsolationIntegrationTest` exists in each service. It asks
the database which tables there are: 34 in the four services, Spring Batch's own ones
included. For each one, connected as the service and in the scope of tenant A, it

- reads everything without a `WHERE`, and finds only A's rows, although B has some
  too. The outbox and the audit log it may not read at all;
- tries to insert a row for B, which is refused;
- aims an update of every column it may change, and a delete, at B's rows, and
  reaches none.

A table that a later migration adds is checked too. The test fails until it has
policies and test data.

## The whole stack with real tokens

`make up` on a database that Stage 6 had left behind, then `make smoke`. Keycloak
issued the tokens. The lines about this stage:

```text
ok    tokens keep tenants and services apart: own token 200, no token 401, another tenant's 404, another tenant's with our id 403, own token at the ledger 401
ok    the audit log has each payment once, asked for by smoke-f793f72a-9546-474e-b22e-f44434077f85
ok    a tenant that sends 300 requests at once is slowed down: 113 x 200, 187 x 429
SMOKE TEST PASSED
```

Then Redis was stopped, and one tenant sent 200 requests at once:

```text
404 107
429 93
slowest 0.089642 s
payment_rate_limit_without_redis_total{application="payment-service"} 200.0
```

`404` is the right answer here, because the requests ask for a payment that doesn't
exist. payment-service stayed ready, and still limited the tenant by itself.

## Do the tests notice a missing protection?

Each protection was removed once in a throwaway copy:

| Removed | Caught by |
|---|---|
| the policies of one table, `hold` | `TenantIsolationIntegrationTest` |
| a connection forgets its last tenant, even if the next user has none | `TenantIsolationIntegrationTest` in `libs/tenancy` |
| the token's tenant counts more than the header | `ApiSecurityTest` |
| a token is only good for the service it names | `ApiSecurityTest` |
| one endpoint needs a token | `EndpointSecurityIntegrationTest` |
| the ledger's changes go into the audit log | `AuditLogIntegrationTest` |
| our own services don't use up a tenant's requests | `RateLimitIntegrationTest` |
| requests that arrive together are counted together | `RedisRateLimiterTest` |

## Problems this stage's checks found

- **The rate limit let everything through under load.** 300 requests at once got in
  each other's way in Redis for longer than the timeout. Each instance then counted
  by itself, and all 300 passed instead of 100
  ([ADR-0032](../adr/0032-rate-limits-in-redis.md)).
- **reconciliation-service couldn't read payments** once tokens were required: its
  client lacked the scope `payments:read`. The end-to-end tests found it. The `403`
  only delayed the reconciliation and didn't change any payment.
- **Any body was accepted, however large.** Writing the OWASP list showed it. Now the
  limit is 64 KiB.
- **The ledger's benchmark no longer started**, because it ran without a web
  environment, which the token check needs. No build runs it, so nothing had failed.

## What this doesn't show

- Nobody attacked this system. The tests try the mistakes that we thought of.
- Row-level security doesn't stop injected SQL. [security.md](../security.md) lists
  this and the other known gaps.
- The end-to-end tests use a small token issuer of their own. Keycloak is only part of
  the smoke test.
