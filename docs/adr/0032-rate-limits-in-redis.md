# ADR-0032: Each tenant has a token bucket in Redis, and payments go on without it

- **Status:** Accepted
- **Date:** 2026-12-28
- **Stage:** 7

## Context

All tenants share the same service, database and PSP connection. One merchant with
a broken retry loop could take all of it. The brief asks for a token bucket per
tenant with Redis and Bucket4j.

## Decision

1. **A tenant may send 50 requests a second to payment-service, and 100 at once
   after a quiet time.** Both are settings under `payment.rate-limit`. These
   numbers are a starting point; the load tests of Stage 10 will show what the
   service can take.
2. **All instances count together, in one Redis bucket per tenant.** With a count
   per instance, the limit would grow with every instance we add.
3. **It is checked after the token and before the body is parsed.** Only a verified
   token says which tenant it is. Nothing has been saved yet, so the client can send
   the same request again, with the same idempotency key.
4. **The answer is 429 with `Retry-After`** and the problem type
   `too-many-requests`.
5. **What our own services and operators do for a tenant doesn't count.** A
   merchant's rush must not hold up the reconciliation of that merchant. They are
   those whose token names no tenant
   ([ADR-0030](0030-tokens-name-the-tenant.md)).
6. **Without Redis each instance counts on its own.** After a request waited
   100 ms in vain, Redis is left alone for a second. The service also starts
   without Redis, and its health check doesn't look at it.
7. **Requests of one tenant that arrive together are counted together.** Bucket4j
   reads a bucket, changes it, and writes it back if nobody else did meanwhile;
   otherwise it tries again. Without this, 300 requests at once to three instances
   got in each other's way for longer than the timeout. Each instance then counted
   on its own, and all 300 got through instead of 100. `RedisRateLimiterTest`
   fails if somebody removes it.

## Alternatives considered

- **Refuse everything while Redis is away.** The limit always holds, but then
  Redis, which only protects us, can stop all payments.
- **Let everything through while Redis is away.** Simpler. But an overload may be
  why Redis is away.
- **Our own Lua script in Redis.** One step instead of read and write, so there is
  nothing to try again. It would be ours to test and maintain. Worth another look
  if many instances get in each other's way.
- **Limits at a gateway.** It would protect against callers without a token too.
  There is no gateway before Stage 11, and it couldn't know the tenant without
  checking the token.

## Consequences

- **Requests without a valid token aren't limited.** They cost a signature check
  at most. The load balancer of Stage 11 has to deal with floods.
- While Redis is away, a tenant can send its limit to each instance.
- Redis holds nothing that matters. If it loses its data, the buckets are full
  again.
- The other services have no limits. Tenants' tokens don't work there
  ([ADR-0030](0030-tokens-name-the-tenant.md)).
- The metric `payment.rate.limit.without.redis` counts the requests that an
  instance counted on its own. `api.refused` with the reason `too-many-requests`
  counts the refused ones.
