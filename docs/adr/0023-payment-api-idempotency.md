# ADR-0023: The payment API saves the key with the payment and the response later

- **Status:** Accepted
- **Date:** 2026-12-25
- **Stage:** 5

## Context

In the ledger, the idempotency key commits together with the work and its
response ([ADR-0015](0015-idempotency-in-the-same-transaction-as-the-work.md)).
That needs work that fits in one transaction. A payment doesn't: it calls the PSP
in the middle, which can take seconds, or a day if the PSP is down. A client that
hears nothing repeats its request, and that must not make a second payment.

## Decision

1. **The key and the payment are inserted in one transaction**, before anything
   is called. From then on this key belongs to this payment.
2. **The request then waits up to 2 seconds for the result.** `201` means the
   payment is finished, successful or not, and `status` says which. `202` means
   it isn't, and `Location` says where to ask. While the PSP is down the status
   is `PENDING_PSP`.
3. **The first response saved is final.** Every retry gets the same text again,
   marked `Idempotency-Replayed: true`, even if the payment has moved on since.
   For news there is `GET /v1/payments/{id}`.
4. **A retry that finds a payment but no response waits for that payment** like
   the first request did. This is what happens after a crash.
5. **Refusals are saved too.** A refund refused today must not succeed when an
   old request is repeated tomorrow.
6. **Same key, different request: `422`.** Concurrent requests with one key take
   turns through an advisory lock.
7. **Refunds lock the original payment** while their total is checked, so two at
   once can't exceed it together (I16).

## Alternatives considered

- **Always answering `202`.** Honest and simple, but clients would have to poll
  even for payments that are finished right away.
- **Waiting until the payment is finished.** A PSP outage would hold every
  client's connection open.
- **Answering a retry with the payment's current state.** Friendlier, but then
  the same request has different answers, and "same key, same response" (I6)
  would no longer hold.

## Consequences

- A client that got `202` has to follow up with `GET`, or register for webhooks
  ([ADR-0035](0035-signed-webhooks-to-merchants.md), since Stage 5b).
- Keys are kept for 7 days, like in the ledger.
- Proven by `PaymentApiIntegrationTest` and `PaymentCrashTest`, where clients
  repeat their requests against a process that keeps dying.
