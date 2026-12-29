# ServiceDown

**Page: act now.** Prometheus hasn't reached any instance of a service for a minute.

**Who notices:** depends on the service. payment-service: merchants, at once. ledger-service: payments are accepted no more, and those on their way wait. notification-service: merchants, whose webhooks come late. reconciliation-service: nobody today.

## Look

1. Is it running? `docker compose -f infra/compose/compose.yaml ps`
2. Its last words: `docker compose -f infra/compose/compose.yaml logs --tail 50 <service>`
3. **overview** → *Services*: only one, or several? Several at once have something in common: the database, or the machine.

## What it can be, and what to do

| What you see | Likely cause | What to do |
|---|---|---|
| Exited, or restarts all the time; the log ends with an exception at startup | A bad configuration, a migration that failed, or no database | Fix or roll back. Flyway says which migration failed |
| Exited with code 137 | Out of memory, or somebody killed it | Start it again. If it was memory, give it more or find the leak |
| It runs, but doesn't answer | It hangs | Keep a thread dump (`docker kill -s QUIT <container>` writes it to the log), then restart it |
| It runs and answers | Prometheus can't reach it | Look at http://localhost:9090/targets |

## It's over when

*Services* says up. **It's safe to restart any service at any time.** Work that was cut off goes on by itself: payments after a minute (their lease), events and webhooks from where they stopped. Then check that nothing waits in **payments** and **events and webhooks**.
