# Load tests

[k6](https://github.com/grafana/k6/releases/tag/v2.4.0) sends payments to a stack of its own: ports
18081 to 18083 and 18180, another database, simulated money. Afterwards the driver checks that the
books show every accepted request exactly once.

## Compare two versions

One run proves nothing on a laptop: in December the same code differed by a factor of 2 to 9 between
two runs ([results](../docs/results/stage-10-local-run.md#what-these-runs-dont-show)). So
`compare.py` lets the versions take turns:

```sh
make env down   # the normal stack has to be off; its database stays
./gradlew bootJar
docker compose -f infra/compose/compose.yaml build ledger-service payment-service mock-psp
caffeinate -i load-tests/compare.py --out /tmp/parts \
    --variant one LEDGERLINE_PERF_FEE_PARTS=1 LEDGERLINE_PERF_MERCHANT_PARTS=1 \
    --variant eight LEDGERLINE_PERF_FEE_PARTS=8 LEDGERLINE_PERF_MERCHANT_PARTS=8
load-tests/stack.sh down
```

- **Add `--plan` first.** It prints the order and roughly how long it takes, and starts nothing.
  The example takes about 26 minutes and heats a laptop. Plug it in and close other programs.
- **The order is** one, eight, eight, one, and so on. Something that grows steadily, like heat,
  then hits both alike.
- **Every turn** starts ledger-service afresh, warms it up for 25 seconds and runs each profile once.
  Then the laptop rests.
- **A version counts as better** only if all its runs beat all runs of the other, with at least four
  each. If there were no difference, that would happen by chance in 2 of 70 comparisons. With many
  rows in the table, expect one such fluke now and then.
- **It refuses to start** while the normal stack runs, and names other containers that might disturb. If more
  of them start meanwhile, `summary.md` says so.
- **`summary.md`** is rewritten after each turn, so you can stop early and keep what is there.

A version is a name with settings for [compose.yaml](compose.yaml) and [run.py](run.py):

- `LEDGERLINE_PERF_FEE_PARTS`: how many balances the account for fees has
  ([ADR-0047](../docs/adr/0047-the-account-for-fees-has-several-balances.md)).
- `LEDGERLINE_PERF_MERCHANT_PARTS`: how many the busy merchant has
  ([ADR-0048](../docs/adr/0048-a-busy-merchant-can-have-several-balances.md)).
- `LEDGERLINE_PERF_IMAGE`: another image of ledger-service.

## Profiles

| Profile | Load | Question |
|---|---|---|
| `steady` | 12 payments a second, 64 merchants | how long does a payment take? |
| `duplicates` | 10 payments a second, 10% of the requests are duplicates | do retries cost anything, and does each payment happen once? |
| `slow-psp` | 10 payments a second, the PSP takes 200 ms longer | who else gets slow? |
| `many-accounts` | 16 clients, 64 merchants | how many payments get through if no merchant is busy? |
| `hot-account` | the same, all pay one merchant | how many payments can one merchant take? |
| `ledger-distributed` | 32 clients post straight to the ledger, 64 merchants, no fee | the best case: hardly anybody shares an account |
| `ledger-hot` | the same, all to one merchant | what does a busy merchant cost? |
| `ledger-fees` | the same, 64 merchants, every posting pays into the one account for fees | what does the account for fees cost? |

- **Payments are 25 rupees,** with the usual fee of 2%, so 50 paise go to the tenant's account for fees.
- **The three `ledger-` profiles** always post one debit and two credits, so they differ only in who
  shares an account. Beside them, 20 postings a second go between accounts that nobody else uses.
  They show whether a busy account slows down the others (`bystanders`).
- **"Clients"** send the next request when the last one is answered. That measures how much gets
  through. A fixed rate measures how long a request takes.

One profile alone, without a comparison:

```sh
load-tests/stack.sh up
load-tests/run.py --profile ledger-fees --out /tmp/fees
```

Each run leaves `report.json` (results, environment, the check of the books, and how long requests waited for a
database connection), `k6.json` (k6's own
summary) and `waits.jsonl` (what Postgres was waiting for, sampled about once a second). Tokens aren't
saved.

## What the stack leaves out

Reconciliation, notifications, the dashboard and monitoring don't run, and traces are off. The limit
on requests per tenant is raised. Kafka and the outbox relays stay on. `load-tests/stack.sh clean`
deletes the benchmark's database, and only that.

The scripts' own logic is tested without containers: `python3 -m unittest discover -s load-tests`.
