# ADR-0022: Webhooks are checked, saved once, and worked on afterwards

- **Status:** Accepted
- **Date:** 2026-12-25
- **Stage:** 5

## Context

The PSP tells us about results and chargebacks through webhooks. Anyone can call
that URL. The PSP sends a webhook again until it gets a 2xx, so it can arrive
twice, late, or after a newer one. And it can be wrong.

## Decision

1. **The signature is checked before anything is parsed.** It is an HMAC-SHA256
   over `<timestamp>.<body>`, on the bytes exactly as they came, compared in
   constant time. Without a valid one the answer is `401`, and only our log says
   why.
2. **The timestamp must be within 5 minutes.** An old recording can't be replayed
   later. The PSP signs each delivery attempt again, so its retries still work.
3. **Within those 5 minutes the event id protects us.** It is saved in
   `webhook_event` in the same transaction as the event's effect. A repeat does
   nothing and gets a `204`. Ids are kept for 30 days.
4. **The receiver only saves.** Posting to the ledger happens afterwards, so a
   slow ledger doesn't make the PSP send everything again.
5. **A webhook is one more source for the saga**, next to the PSP's response and
   the status check. All three use the same code: the first definite result
   counts, the same one again changes nothing, and a contradiction opens an
   incident and changes nothing. `PROCESSING` is never news.
6. **Several secrets can be valid at once**, so the secret can be replaced
   without losing webhooks.
7. **Unknown event types get a `204`** and a log line. A signed event we can't
   read gets a `400` and an error in the log.
8. **A chargeback is posted by itself only if the payment came from outside to a
   merchant.** The merchant is debited, below zero if need be, plus the PSP's fee
   (E5). It waits until the payment itself is posted.
9. **Any other chargeback is saved, not posted, and opens an incident.** For a
   top-up, the wallet may be empty and must not go below zero (I5). Who bears
   that loss is a business decision (DOMAIN.md §13).
10. **A payment that was refunded and is then charged back** is posted all the
    same, because the PSP takes the money either way. An incident says that the
    payer got it twice.

## Alternatives considered

- **Doing the work before answering.** One step less, but the PSP's timeout would
  then limit how long the ledger may take.
- **Treating a webhook only as a hint to ask the status endpoint.** This trusts
  the sender less. It also makes webhooks useless exactly when that endpoint is
  down. The signature already says who sent it.
- **IP allow-lists instead of signatures.** They say where a request came from,
  not that nobody changed it.

## Consequences

- Clocks have to be right within 5 minutes, ours and the PSP's.
- The secret must be at least 32 characters. If none is set the service starts,
  refuses every webhook, and depends on status checks alone.
- Anyone who has the secret can confirm payments that never happened. Stage 6
  notices, because such a payment isn't in the settlement file.
- Proven by `WebhookSignatureTest` (with a signature made by OpenSSL),
  `WebhookIntegrationTest` and `PspFailureTest`.
