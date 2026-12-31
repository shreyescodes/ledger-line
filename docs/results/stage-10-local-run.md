# Stage 10 local performance run

The [comparison in turns](#the-queue-for-credits-compared-in-turns) is the one to rely on. The runs above
it came first and were too few and too short to decide anything.

## Method

Both versions ran against the same isolated Docker Compose project on
macOS 27.3.1, arm64, with 10 logical CPUs and a Docker VM with 10 CPUs and
about 7.7 GiB of RAM. The JVM was Temurin 25.0.5, Postgres was 18.6, and
the load generator was k6 2.4.0 on the host. The regular local stack stayed online with its background jobs. The load
generator targeted the isolated stack only.

The first baseline used the Stage 9 (`v0.9`) ledger image. Both experimental
variants reused that image and replaced its application JAR. The payment
service, database, broker and mock PSP images stayed fixed. The admission
control comparison used the same ledger image with the local queue switched
off and on. The control repeated the two hot profiles. Each profile used a fresh tenant,
64 funded wallets and 16 merchant accounts, with a 23-minor-unit payment.
The low amount rounds the fee to zero and isolates merchant locking.
Each suite started with a payment warm-up and a direct ledger warm-up.
The measurement windows were 12 seconds. The HTTP percentiles measure
acknowledgements. The driver separately checks final saga states and matches
them to merchant postings. PostgreSQL CPU is an average over the k6 process.
A value of 100% means one core. A backend sampled as waiting may appear in
more than one sample.

The load tests have changed since. Those used here are in commit `e2b7284`,
under `load-tests/`. The saved reports include the exact image IDs.

## Rejected experiment

Combining the projection and posting writes into one data-modifying SQL
statement passed the ledger tests, then regressed under load. The direct
hot probe acknowledged 121.5 transfers/s at p95 5,121.0 ms, down from
220.1 transfers/s at p95 544.4 ms. k6 dropped 1,183 iterations in the SQL
batch run. The committed transfers passed the ledger checks in both runs.
The [baseline](stage-10/baseline/ledger-hot/report.json) and
[SQL batch trial](stage-10/rejected-sql-batch/ledger-hot/report.json) are saved.
The code change was reverted.

## Correctness checks

`./gradlew --max-workers=2 :services:ledger-service:build` used PostgreSQL
through Testcontainers. The run covered credit admission, idempotency,
holds, event ordering, tenant isolation, and concurrent transfers. Excerpts:

```text
ConcurrentTransfersIntegrationTest > thousandParallelTransfersAcrossTenAccountsKeepEveryInvariant(PostingStrategyName) > ORDERED_LOCKS PASSED
IdempotencyIntegrationTest > fiftyConcurrentRetriesHaveExactlyOneEffect(PostingStrategyName) > ORDERED_LOCKS PASSED
CreditAdmissionTest > aBusyRecipientQueuesWithoutBlockingAnUnrelatedCredit() PASSED
BUILD SUCCESSFUL in 2m 11s
```

## Measurements

| Image or setting | Profile | p50 ms | p95 ms | p99 ms | HTTP writes/s | HTTP errors | Dropped iterations | Postgres CPU |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| baseline | `steady` [raw](stage-10/baseline/steady/report.json) | 48.7 | 202.5 | 241.0 | 12.1 | 0.0% | 0 | 26.0% |
| baseline | `duplicates` [raw](stage-10/baseline/duplicates/report.json) | 42.2 | 233.9 | 278.8 | 11.2 | 0.0% | 0 | 21.5% |
| baseline | `hot-account` [raw](stage-10/baseline/hot-account/report.json) | 56.1 | 502.3 | 790.6 | 18.1 | 0.0% | 0 | 48.5% |
| baseline | `slow-psp` [raw](stage-10/baseline/slow-psp/report.json) | 245.9 | 358.0 | 383.4 | 10.1 | 0.0% | 0 | 22.6% |
| baseline | `ledger-distributed` [raw](stage-10/baseline/ledger-distributed/report.json) | 5.0 | 32.5 | 215.7 | 220.1 | 0.0% | 0 | 56.6% |
| baseline | `ledger-hot` [raw](stage-10/baseline/ledger-hot/report.json) | 4.3 | 544.4 | 706.0 | 220.1 | 0.0% | 0 | 53.4% |
| queue-off | `hot-account` [raw](stage-10/queue-off/hot-account/report.json) | 184.5 | 1,180.7 | 1,415.3 | 18.1 | 0.0% | 0 | 68.4% |
| queue-off | `ledger-hot` [raw](stage-10/queue-off/ledger-hot/report.json) | 1,506.3 | 4,717.0 | 5,239.7 | 157.0 | 0.0% | 756 | 78.7% |
| queue-on | `steady` [raw](stage-10/queue-on/steady/report.json) | 148.4 | 1,018.6 | 1,166.2 | 12.1 | 0.0% | 0 | 58.2% |
| queue-on | `duplicates` [raw](stage-10/queue-on/duplicates/report.json) | 42.2 | 123.6 | 255.4 | 11.2 | 0.0% | 0 | 29.9% |
| queue-on | `hot-account` [raw](stage-10/queue-on/hot-account/report.json) | 41.4 | 342.3 | 567.3 | 18.0 | 0.0% | 0 | 40.5% |
| queue-on | `slow-psp` [raw](stage-10/queue-on/slow-psp/report.json) | 11,729.4 | 12,000.8 | 12,001.3 | 3.8 | 39.1% | 75 | 69.7% |
| queue-on | `ledger-distributed` [raw](stage-10/queue-on/ledger-distributed/report.json) | 34.5 | 720.4 | 1,002.3 | 220.0 | 0.0% | 0 | 96.5% |
| queue-on | `ledger-hot` [raw](stage-10/queue-on/ledger-hot/report.json) | 1,697.3 | 4,764.6 | 5,005.2 | 160.8 | 0.0% | 711 | 51.0% |
| queue-on retry | `slow-psp` [raw](stage-10/queue-on-retry/slow-psp/report.json) | 264.2 | 1,044.0 | 1,352.7 | 10.1 | 0.0% | 0 | 43.0% |

### What these runs don't show

They don't show that the queue makes payments faster. With the queue off, the ledger runs the same code
as the baseline, so those two should agree. They don't:

| Same code, p95 | Baseline, 06:52 UTC | Queue off, 07:05 UTC | Factor |
| --- | ---: | ---: | ---: |
| `hot-account` | 502 ms | 1,181 ms | 2.4 |
| `ledger-hot` | 544 ms | 4,717 ms | 8.7 |

So chance alone moved these numbers by a factor of 2 to 9. The gain on `hot-account` with the queue on is
a factor of 3.5, which is inside that range, and `ledger-hot` didn't gain. Against the baseline, the version with the queue was slower in four of the six profiles, and it
dropped 711 iterations of `ledger-hot` where the baseline dropped none:

| p95 | Baseline | Queue on |
| --- | ---: | ---: |
| `steady` | 203 ms | 1,019 ms |
| `duplicates` | 234 ms | 124 ms |
| `hot-account` | 502 ms | 342 ms |
| `slow-psp` | 358 ms | 12,001 ms, then 1,044 ms in a second run |
| `ledger-distributed` | 33 ms | 720 ms |
| `ledger-hot` | 544 ms | 4,765 ms |

Either the laptop was busier later on, or the queue costs more than it saves. One run of 12 s per
profile can't tell which. The SQL batch was rejected on the same thin evidence. To settle it: several
runs of each version in turns, with nothing else running. The [load tests](../../load-tests/README.md)
now work that way, and the [comparison](#the-queue-for-credits-compared-in-turns) is below.

The amount of 23 minor units also hides something. Its fee is zero, and with a fee every merchant
payment of a tenant writes to the same `FEE_REVENUE` account. That one is hot whoever the merchant is,
and the queue makes all these payments wait for each other
([ADR-0044](../adr/0044-queue-contending-credits-before-the-database.md)).

### Row locks

The same-image comparison uses ledger row-lock observations for PostgreSQL
`tuple` and `transactionid` waits, summed across the periodic samples.

| Same-image profile | Queue off, p95 | Queue on, p95 | Queue off/on, writes/s | Queue off/on, row-lock observations |
| --- | ---: | ---: | ---: | ---: |
| `hot-account` | 1,180.7 ms | 342.3 ms | 18.1 / 18.0 | 3 / 0 |
| `ledger-hot` | 4,717.0 ms | 4,764.6 ms | 157.0 / 160.8 | 89 / 0 |

At about 18 payments/s to one merchant, end-to-end p95 was 1,180.7 ms
with the queue off and 342.3 ms with it on in the same-image comparison. Both runs had zero HTTP
errors and zero dropped iterations. Every acknowledged original matched a
completed payment and one merchant posting.

The direct hot probe offered 220 transfers/s. The queue reduced sampled
PostgreSQL row-lock waits from 89 to zero. Accepted throughput was 157.0
versus 160.8 writes/s, with 756 and 711 dropped iterations, respectively.
Postgres averaged 78.7% of a core with the queue off and 51.0% with it on.
Direct p95 was roughly unchanged. The queue relocates contention to the
service, and this short overload probe still leaves the merchant row as the
serialization point. These figures describe this local stack and load window.

The duplicate workload made 14 concurrent replay requests out of 135 writes
with the queue on. Every replay matched its original response. The 121
original payments produced 121 merchant postings. The slow-PSP run with the
queue on had 18 client timeouts and 75 dropped iterations. All 46 submitted
payments eventually completed, including the payments whose callers did not
receive an acknowledgement. The ledger invariants held. A separate retry at
the same offered rate returned 121 successful acknowledgements, with 121
completed payments, 121 merchant postings and no drops. Both runs are in the table.

## The queue for credits, compared in turns

The queue was removed after this ([ADR-0044](../adr/0044-queue-contending-credits-before-the-database.md)).

31 December 2026, commit `c1590f3`, [scripts and profiles](../../load-tests/README.md). The same image with the
queue off and on, eight turns in the order off, on, on, off, off, on, on, off. Each profile ran 20 seconds per
turn, so each figure is the median of four runs, with the lowest and highest behind it. Payments were 25
rupees, with a fee. All 32 runs finished without a failed request, and each time the books showed every
accepted request exactly once.

| Profile | Measure | Queue off | Queue on | Clearly better |
|---|---|---:|---:|---|
| `hot-account`: payments to one merchant | accepted/s | 96 (86 to 114) | 78 (74 to 88) | not clear |
| | p95 | 304 ms (266 to 358) | 419 ms (411 to 442) | **off** |
| `ledger-hot`: straight to the ledger, one merchant | accepted/s | 293 (216 to 389) | 302 (123 to 332) | not clear |
| | p95 | 308 ms (203 to 421) | 245 ms (184 to 661) | not clear |
| | bystanders p95 | 352 ms (138 to 559) | 23 ms (19 to 88) | **on** |
| `ledger-fees`: one account for fees, 64 merchants | accepted/s | 348 (286 to 421) | 332 (270 to 344) | not clear |
| | p95 | 250 ms (192 to 328) | 175 ms (163 to 320) | not clear |
| | bystanders p95 | 240 ms (159 to 341) | 25 ms (12 to 73) | **on** |
| `ledger-distributed`: 64 merchants, no fee | accepted/s | 619 (449 to 808) | 727 (537 to 753) | not clear |
| | p95 | 130 ms (101 to 176) | 106 ms (103 to 171) | not clear |
| | bystanders p95 | 235 ms (133 to 375) | 190 ms (132 to 295) | not clear |

"Clearly better" means that all four runs beat all four of the other version. Every report is in
[stage-10/queue/](stage-10/queue/).

What this says:

- **The queue doesn't let more payments through.** One row still takes one payment after the other,
  wherever the others wait.
- **It slows down payments to a busy merchant.** These go through payment-service, as real ones do.
- **It protects everybody else.** `bystanders` are postings between accounts that nobody else uses. With the
  queue off, about eight database connections were waiting for the busy row whenever we looked, so the others
  had to wait for a free connection. With the queue on, none were.
- **The account for fees costs as much as a busy merchant.** `ledger-fees` spreads its payments over 64
  merchants and is still about as slow as `ledger-hot`, at roughly half of what `ledger-distributed` gets
  through. Every tenant that charges fees has this problem, not only one with a busy merchant.

How far to trust it: the laptop ran on battery in low power mode the whole time, so the absolute numbers are
low, and only the comparison counts. Containers of other projects were running
([list](stage-10/queue/setup.json)), and code was being edited meanwhile. What one version got through
differed by up to a factor of 2.7 between its turns, which is why most rows stay undecided.
