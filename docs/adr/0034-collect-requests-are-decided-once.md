# ADR-0034: Merchants ask, customers decide once, and approving creates the payment

- **Status:** Proposed
- **Date:** 2026-12-28
- **Stage:** 5b

## Context

A collect request turns a payment around: the payee asks, and the payer says yes or
no. The brief wants REQUESTED → APPROVED, DECLINED or EXPIRED. Three questions:

- **Who may ask?** Fraudsters sent such requests to strangers, who approved them by
  mistake. NPCI ended them between private people on UPI from 1 October 2025
  ([report](https://yourstory.com/2025/08/npci-to-ends-p2p-collect-requests-on-upi-by-october-amid-fraud-concerns)).
  Requests from merchants went on, but are being phased out for some apps as well
  ([Cashfree](https://www.cashfree.com/docs/payments/manage/payment-methods/upi-collect)).
- **What if several decisions arrive at once?** The customer taps twice, declines on
  another phone, and the time runs out in the same second.
- **What if the approval is saved but the payment isn't, or the other way round?**

## Decision

1. **Only merchants can ask, and only customers can be asked.** The request is refused
   if the payee isn't a merchant's account or the payer's address doesn't lead to a
   wallet.
2. **A request is decided once.** Whoever decides locks its row and looks at the
   status again. A trigger refuses any change after that.
3. **Approving creates the payment in the same transaction.** It is an ordinary
   payment from the wallet to the merchant, with its own saga, fee and risk check. The
   answer is the same as for `POST /v1/payments`.
4. **One yes is good for one attempt.** If the payment fails, for lack of money for
   example, the request stays APPROVED. The merchant has to ask again.
5. **The clock decides when a request has expired, not the job.** Approving is refused
   from `expiresAt` on, and `GET` says EXPIRED. The job saves that afterwards, so that
   others hear about it. The database refuses decisions after `expiresAt` too.
6. **The tenant's application makes sure that it is the customer who decides.** We only
   see the application's token. This is where a real app asks for a PIN.
7. **Each change is an event**, `payment.collect.changed`, in the same transaction.
   Two for each request: REQUESTED, then the outcome.

A customer has 30 minutes, or what the merchant sets, from one minute to 30 days.

## Alternatives considered

- **A `REQUESTED` state for payments.** Then every query about payments would have to
  leave out some that nobody agreed to, and the saga would wait for people.
- **Going back to REQUESTED when the payment fails.** The customer would see the same
  request again without knowing why, and could pay it hours later.
- **Letting only the job expire requests.** While it is stopped, old requests could
  still be approved.
- **A scope of its own for approving.** It would only help if a tenant had separate
  applications for merchants and customers. It can be added then.

## Consequences

- Whoever has a tenant's token can approve requests in that tenant's name, just as it
  can already pay from any of its wallets.
- A payer at another bank can't be asked. The PSP would have to do that.
- A merchant can't take a request back. It can only let it run out.
- Nothing limits how many requests one merchant sends to one customer, except the rate
  limit for the whole tenant.
- Proven by `CollectRequestIntegrationTest`. Its race has 40 rounds in which 8
  approvals, 8 declines and the expiry job arrive together, and in 26 of them the time
  runs out as well. It fails if the row lock is removed.
