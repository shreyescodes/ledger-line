# DatabaseConnectionsUsedUp

**Ticket: on the next working day.** Threads of a service have been waiting for a database connection for 2 minutes. If requests fail or get slow, the SLOs page.

**Who notices:** whoever calls that service.

## Look

1. **one service** → *Database connections*. All in use, or none?
2. **overview** → *Threads waiting for the database*: only one service, or all? They have databases of their own, but one Postgres.
3. What the connections do: [slow queries and locks](README.md#database).

## What it can be, and what to do

| What you see | Likely cause | What to do |
|---|---|---|
| None in use, and threads wait | Postgres is down or can't be reached | `docker compose -f infra/compose/compose.yaml ps postgres`, then its log. The services come back by themselves |
| All in use; the queries wait for a `Lock` | One transaction holds up the others | [Find it](README.md#database). End it with `SELECT pg_terminate_backend(<pid>)` if nobody needs it: our services repeat what was cut off |
| All in use; queries run for seconds | A missing index, or a plan that went wrong | `EXPLAIN` it. Often `ANALYZE <table>` helps at once |
| All in use; queries are fast | More work than the pool can take | A bigger pool only helps if Postgres has processors to spare |

## It's over when

No thread waits, and requests are as fast as before.
