# ADR-0021: Calls to the PSP go through a bulkhead, retries, a breaker and a time limit

- **Status:** Accepted
- **Date:** 2026-12-25
- **Stage:** 5

## Context

The PSP can be slow, fail, or stop answering. Without protection each problem
becomes ours: requests pile up behind a dead PSP, and retries hit it hardest when
it is struggling. The brief asks for Resilience4j with a circuit breaker, retry
with backoff and jitter, a time limiter and a bulkhead. How they are nested
decides what they do.

## Decision

From the outside in, for sending a payment:

| Layer | Setting | Why it is there |
|---|---|---|
| Bulkhead | 50 at once, wait up to 0.5 s | a slow PSP can't take over the service. Held during all attempts |
| Retry | 3 attempts, pauses from 0.2 s, doubling, partly random | safe because the payment id is the PSP's idempotency key |
| Circuit breaker | opens at 50% failed or 80% slow of the last 20 attempts, for 10 s, then 3 trial calls | sits inside the retry, so it counts every attempt, and an open breaker stops the retries |
| Time limit | 3 s per attempt | covers the whole exchange, including a body that never ends |

1. **Permission comes first.** The gateway asks bulkhead and breaker before the
   saga saves `PSP_SUBMITTED`. If either says no, nothing was sent, and the
   payment waits as `PENDING_PSP`.
2. **An error is sorted by one question: can the PSP have it?** If no attempt got
   a connection, the payment goes back to the queue. If the PSP answered 400 or
   422, it refused the payment. Everything else, such as a timeout, a 5xx, a
   broken connection or a response that makes no sense, is "no answer" and leads
   to `PSP_UNKNOWN`.
3. **Status checks have a breaker and a bulkhead of their own**, so a broken
   submit endpoint doesn't stop us from asking about payments already sent. The
   adapter doesn't retry them: the saga asks again later anyway.
4. **"Not found" is believed only when it is final.** Each payment is sent with a
   deadline (5 minutes) after which the PSP must not execute it. Before the
   deadline plus one minute for clock differences, "not found" may only mean "not
   yet". A 404 without the PSP's own error code is no answer at all: a wrong URL
   must never cancel a payment.
5. **The queue starts moving by itself.** The breaker half-opens without waiting
   for a call, and that wakes the queued payments, oldest first and only as many
   as the breaker lets through.
6. **Only the core Resilience4j modules are used**, wired by hand in
   `ResilientPspGateway`. The order above is then visible in one place, not
   implied by annotations.

## Alternatives considered

- **The Spring Boot starter with annotations.** Less code. But the order of the
  layers is a global setting, and "ask for permission, save, then send" doesn't
  fit into one annotated method.
- **Breaker around the retry.** Three failed attempts would count as one, so the
  breaker would open later.
- **No retries, only status polling.** Correct too, but every short hiccup would
  put a payment in doubt for a second or more.
- **One breaker for both endpoints.** Failing submissions would also block the
  status checks that resolve them.

## Consequences

- A call can take about 10 seconds in the worst case. The API answers after 2
  seconds with `202` and the payment goes on in the background.
- The numbers are starting values. Stage 10 has to test them under load.
- Each instance has its own breaker. Several instances each need their own
  failures before they stop calling.
- The deadline relies on the PSP honouring it. Our simulator does. With a real
  PSP this has to be in the contract, or "not found" can never be final.
- Proven by `ResilientPspGatewayTest`, which covers each breaker transition, and
  by `PspFailureTest`, which runs every failure mode against the real jars.
