# ADR-0035: Webhooks to merchants are queued with the event, signed, and sent until they arrive

- **Status:** Proposed
- **Date:** 2026-12-28
- **Stage:** 5b

## Context

A client that gets `202` for a payment has to ask again and again what became of it. A
merchant that waits for a customer to answer a collect request has to do the same. The
brief wants signed webhooks with retries, backoff and a place for those that never
arrive.

The other side of a webhook is somebody else's server. It is slow, down, or gone, and
we can't fix it. And merchants choose the URL, so they decide where our service sends
requests. Such a service can be made to call the ledger, or the address where clouds
hand out credentials (server-side request forgery).

## Decision

**What is sent**

1. **An endpoint belongs to one account** and hears about that account only: finished
   payments, and changes of collect requests. The body has a list of fields made for
   merchants. It leaves out the other side's account and the fee.
2. **The format is [Standard Webhooks](https://www.standardwebhooks.com)**, so merchants
   can check signatures with an existing library. `webhook-id` is the event's id and is
   the same in every attempt. The time is new in each attempt, and signed too.
3. **Secrets are derived, not stored.** Each one is computed from the service's key, the
   endpoint's id and a version number (HKDF). A stolen copy of the database can't sign
   anything. After a change of secret, both are used for a day.

**How it gets there**

4. **The webhook is queued in the transaction that marks the event as handled.** From
   then on a crash can't lose it.
5. **Sending happens outside any transaction.** An instance claims what is due for one
   minute, sends it, and saves the result. If it crashes, the minute runs out and the
   webhook is due again.
6. **Ten attempts in a little more than three days**, at the pauses the specification
   suggests. Each is up to a fifth longer, so that they don't all come back together.
   `Retry-After` can make a pause longer, but never longer than a day.
7. **After the last attempt it is set aside as `DEAD`.** The merchant sees it with the
   last answer, and can have it sent again. Everything is kept for 30 days.
8. **`410 Gone` stops an endpoint.** Its webhooks wait until the merchant enables it, so
   a wrong 410 loses nothing.
9. **Each endpoint gets its own share.** The claim takes at most 10 per endpoint, and an
   endpoint with 10 on their way gets no more. One that hangs doesn't hold up the others.

**Where it may go**

10. **Only HTTPS, on port 443 or 8443, to a public address.** The name is looked up when
    the endpoint is registered and again before each attempt. If one of its addresses
    isn't on the internet, nothing is sent.
11. **Redirects aren't followed, and answers aren't read.** Merchants see the status and
    nothing else, so our service can't be used to look at anything.

## Alternatives considered

- **Kafka's retry topics for the attempts, too.** They fit pauses of seconds or minutes.
  Here one merchant's outage would block a topic for days, and nobody could look up or
  repeat a single webhook.
- **The format the PSP uses for us (ADR-0022).** We have the code already. But every
  merchant would have to write their own check.
- **Storing the secrets encrypted.** It needs a key as well, plus a column that must never
  leak. It would make it easier to replace the key.
- **Connecting to exactly the address that was checked.** That closes the gap described
  below, but Java's HTTP client can't do it. It would take another client library, or a
  proxy for outgoing requests.
- **Sending in order.** One webhook that fails would hold up all later ones of its
  endpoint. The body has a time, and the API always knows the current state.

## Consequences

- **Webhooks can come twice, and out of order.** After a crash we can't know whether the
  receiver got one. Merchants have to remember the ids they have seen.
- **A name can change between our look-up and the connection.** An attacker who manages
  that reaches an internal server, but sends it no request: that server has no certificate
  for the attacker's name. What remains is a connection attempt. In production the
  network should block that too (Stage 11).
- **If the service's key changes, every secret changes at once.** There is no overlap for
  that. Whoever has the key can sign as us for every merchant.
- An endpoint that never works keeps getting new webhooks, each with its ten attempts.
  Nobody is told by mail. `webhooks_dead_total` counts what was given up.
- We don't check that the account exists or is a merchant's. An endpoint for any other id
  just never hears anything.
- Proven by `WebhookCrashTest` (the service is killed again and again while receivers
  fail), `WebhookDeliveryIntegrationTest`, `DeliveryClaimIntegrationTest`,
  `PublicInternetOnlyTest`, and `StandardWebhookTest` with a signature made by OpenSSL.
