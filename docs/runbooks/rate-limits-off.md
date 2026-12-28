# RateLimitsOff

**Ticket: on the next working day.** Redis doesn't answer, so payment-service lets every request through ([ADR-0032](../adr/0032-rate-limits-in-redis.md)).

**Who notices:** nobody, as long as nobody sends too much.

## Look

1. **payments** → *Requests without a rate limit*: since when, and is it every request?
2. `docker compose -f infra/compose/compose.yaml ps redis`, then its log.
3. **overview** → *Requests per second*: does somebody use the chance?

## What it can be, and what to do

| What you see | Likely cause | What to do |
|---|---|---|
| Redis is down |  | Start it again. It holds nothing that has to be restored: all buckets start full |
| Redis runs, but is slow | Its memory is full, or somebody runs `KEYS` | `docker compose -f infra/compose/compose.yaml exec redis redis-cli slowlog get` |
| Far more requests than usual | One tenant sends too much while nobody stops it | Disable that tenant's client in Keycloak. Its token is valid for 5 more minutes |

## It's over when

*Requests without a rate limit* is back at 0.
