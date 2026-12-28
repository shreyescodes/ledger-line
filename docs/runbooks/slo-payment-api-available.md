# SLO payment-api-available: requests fail

**Page or ticket, depending on how fast.** More requests to payment-service get a 5xx than the 0.1% that we allow ourselves in 30 days.

**Who notices:** merchants. Their payment requests fail. A retry with the same key is safe, and good clients do that.

## Look

1. **one service** → payment-service → *Endpoints that failed*: all of them, or one? `UNKNOWN` means that the request failed before it reached an endpoint.
2. **one service** → *Database connections*, *Calls to others that fail*, *Warnings and errors logged*.
3. The errors themselves: [errors of a service](README.md#logs).

## What it can be, and what to do

| What you see | Likely cause | What to do |
|---|---|---|
| All endpoints, *Services* says DOWN | payment-service is gone or restarting | [service-down](service-down.md) |
| All endpoints; threads wait for a connection, or none is in use | Postgres is down, slow, or something holds locks | [database-connections-used-up](database-connections-used-up.md) |
| `UNKNOWN` with status 503 | Tokens can't be checked, because Keycloak doesn't give out its keys. Known keys stay valid, so this mostly hits an instance that just started | Bring Keycloak back. Don't restart payment-service: that makes it forget the keys it has |
| One endpoint, since a deployment | A bug | Roll back |
| `POST /v1/payments` only, and calls to the ledger fail | The ledger is asked about the accounts before a payment is accepted | Look at ledger-service the same way |

## It's over when

*How fast the error budgets are used up* is below 1. If the budget is gone, reliability work comes before new features (docs/slo.md).
