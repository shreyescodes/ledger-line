# Stage 10 load tests

Only the simulated stack on loopback ports 18081–18083 is targeted. The
benchmark uses a separate Docker Compose project and database volume. Start it
after building the local service images with `make up`. Use the
[k6 v2.4.0 release](https://github.com/grafana/k6/releases/tag/v2.4.0):

```sh
load-tests/stack.sh up
K6_BIN=k6 load-tests/suite.sh /tmp/ledgerline-baseline
load-tests/stack.sh down
```

Set `LEDGERLINE_PERF_IMAGE` to choose another prebuilt ledger image. Recreate
the ledger container by running `load-tests/stack.sh up` with the new image.
Set `LEDGERLINE_PERF_ADMISSION=false` when starting the stack to measure the
current ledger with the local credit queue disabled. Keep the other services
and test settings fixed between runs. The normal
development stack can stay online. Record any other work it does during the
benchmark.

`load-tests/run.py --profile hot-account --out /tmp/hot` runs a single scenario.
Each scenario creates a fresh tenant, funds 64 customer wallets, and opens 16
merchant accounts through the APIs. Each write transfers 23 INR minor units,
so the 2% merchant fee rounds to zero. That isolates merchant balance contention
from writes to the shared fee account.

| Scenario | Offered work |
| --- | --- |
| `steady` | 12 new payments per second across 16 merchants |
| `duplicates` | 10 new payments per second. Every ninth iteration sends two concurrent copies with the same key, targeting 10% duplicate HTTP writes |
| `hot-account` | 18 new payments per second to one merchant |
| `slow-psp` | 10 new payments per second across 16 merchants, with 200 ms of simulated PSP latency |
| `ledger-distributed` | 220 direct ledger transfers per second across 16 merchants |
| `ledger-hot` | 220 direct ledger transfers per second to one merchant |

The direct pair isolates the ledger from the payment saga and PSP. The benchmark
stack raises the payment API's per-tenant limit and disables trace sampling to
keep the benchmark focused on service and database work. Kafka and the outbox
relays stay on. The benchmark keeps reconciliation and notifications off.

k6 uses [constant arrival rate](https://grafana.com/docs/k6/latest/using-k6/scenarios/executors/constant-arrival-rate/).
An HTTP success is a 201 or 202 acknowledgement. The driver also checks every
acknowledged original against the committed merchant ledger entries, final saga
outcomes and the invariant verifier. A dropped iteration generated no HTTP
request and is reported separately from HTTP errors. Writes per second use the
scheduled window as the denominator and include requests draining during grace.
Postgres CPU is measured from the benchmark container's cgroup during the k6
process. The Docker Postgres container needs cgroup v2 for that reading. A reading of 100% is one CPU. Wait samples count observations of active
backends and serve as diagnostics. Each sample is a snapshot of active backends. `k6.json` contains the k6 output, `waits.jsonl` the database
samples, and `report.json` the accounting checks and environment. The saved
results contain no access tokens.

The default measurement window is 15 seconds. Use `BENCH_SECONDS` to set the
same duration on both sides of a comparison. Run multiple pairs before treating
the results as capacity estimates.

To compare two ledger builds on the same runtime image, replace just the JAR:

```sh
./gradlew :services:ledger-service:bootJar
docker build -t ledgerline/ledger-service:perf-candidate -f - . <<'DOCKERFILE'
FROM ledgerline/ledger-service:local
COPY --chmod=0644 services/ledger-service/build/libs/ledger-service.jar /app/app.jar
DOCKERFILE
export LEDGERLINE_PERF_IMAGE=ledgerline/ledger-service:perf-candidate
LEDGERLINE_PERF_ADMISSION=false load-tests/stack.sh up
BENCH_SECONDS=12 load-tests/suite.sh /tmp/ledgerline-queue-off
LEDGERLINE_PERF_ADMISSION=true load-tests/stack.sh up
BENCH_SECONDS=12 load-tests/suite.sh /tmp/ledgerline-queue-on
```
