# ADR-0033: A payment address leads to one account forever, and only payment-service knows it

- **Status:** Proposed
- **Date:** 2026-12-28
- **Stage:** 5b

## Context

UPI made addresses such as `alice@acme` popular (VPA, virtual payment address): easy
to remember, and they don't give away the account. Two things can go wrong with them:

- **Money reaches the wrong person.** Alice gives up her address, somebody else gets
  it, and a friend still has the old one saved.
- **They are personal data.** Many are phone numbers. DOMAIN.md §4.3 keeps such data
  out of the ledger, whose rows can never be deleted.

## Decision

1. **An address belongs to one account forever.** Giving it up marks the row as
   released, and nobody can pay to it any more. Its own account can take it back;
   any other gets `409`. The service has no right to change the account or to delete
   the row.
2. **Addresses are unique within a tenant.** Payments stay inside a tenant, so nobody
   ever has to find an address across tenants.
3. **They are stored in payment-service's `payment_address` table and nowhere else.**
   Payments, events and the audit log contain the account or the address's id.
   URLs contain the id too, because servers and proxies log URLs.
4. **`Vpa` doesn't show itself.** `toString()` and error messages leave the name out,
   so an address can't get into a log by accident.
5. **A payment looks the address up in the transaction that creates it.** A retry
   gets the first answer, whatever happened to the address in the meantime.

## Alternatives considered

- **Free an address again after a waiting time**, as phone companies do with numbers.
  Any waiting time is a guess about how long people keep old contacts.
- **An alias column in the ledger's account table.** Then the ledger would hold
  personal data, and every rename would be a change to the books' master data.
- **Addresses that are unique across tenants, with a directory**, as real UPI has. It
  only makes sense once tenants can pay each other.
- **Encrypting the addresses.** The key would sit next to the database. Better done
  for the whole disk, in Stage 11.

## Consequences

- A person who gives up an address blocks it for everybody else. That is the price.
- To delete somebody's data, the address in the row must be replaced by something
  meaningless. There is no function for it yet.
- Registering an address asks the ledger whether the account exists. While the ledger
  is down, the answer is `503`.
- Whoever has a tenant's token can find out whether an address exists there, by trying
  to pay to it. The rate limit slows that down
  ([ADR-0032](0032-rate-limits-in-redis.md)).
- Proven by `PaymentAddressIntegrationTest`. One of its tests looks for an address in
  every table of the database and finds it in one.
