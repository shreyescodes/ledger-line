# PaymentIncidentOpen

**Ticket: on the next working day.** payment-service found something about money that doesn't fit together. It never guesses in such a case, but leaves it to a person.

**Who notices:** possibly a customer or merchant. The detail of the incident says who.

## Look

1. What it is: [open incidents](README.md#database).
2. The story of its payment: [its history](README.md#database) and [its log lines](README.md#logs).

## What it can be, and what to do

| What you see | Likely cause | What to do |
|---|---|---|
| `CONTRADICTING_OUTCOME` | The PSP said something else before, or a different amount | The first outcome counts. Ask the PSP which is right |
| `UNKNOWN_PAYMENT` | The PSP tells us about a payment that we don't have | Ask the PSP. If the money is in the settlement file, reconciliation parks it |
| `LEDGER_REFUSED` | The PSP executed a payment that the ledger won't post. The payment is parked until somebody lets it go on | Remove the reason, for example an account that is missing. Then set `next_attempt_at = now()` for this payment, and it goes on |
| `CHARGEBACK_NOT_POSTED` | The merchant doesn't have enough money for a chargeback, or the payment never finished | Settle it with the merchant, then post it by hand with `POST /v1/transactions` |
| `REFUNDED_AND_CHARGED_BACK` | The customer got the money twice | Contest the chargeback at the PSP |

## It's over when

The incident is closed. There is no API for that yet (Stage 9), so do it in the database and say what you did:

```sql
UPDATE incident SET resolved_at = now(), resolution = 'what you found and did' WHERE id = ...;
```
