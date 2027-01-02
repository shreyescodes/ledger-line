# Stage 10 local performance run

Two comparisons in turns are the ones to rely on: [the queue for credits](#the-queue-for-credits-compared-in-turns)
and [one balance or eight, the second time](#the-second-time-on-battery-throughout). That one also has the figures
for steady load, duplicate requests and a slow PSP. The runs above them came first and were too
few and too short to decide anything.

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

## One balance or eight for busy accounts

We compared them twice on the same day. The power changed during the first comparison, so the
[second](#the-second-time-on-battery-throughout) is the one to rely on.

### The first time

2 January 2027, commit `8c2a806`, [scripts and profiles](../../load-tests/README.md). The tenant's account for
fees and the busy merchant had one balance each, or eight
([ADR-0047](../adr/0047-the-account-for-fees-has-several-balances.md),
[ADR-0048](../adr/0048-a-busy-merchant-can-have-several-balances.md)). Eight turns in the order one, eight,
eight, one, one, eight, eight, one, with 20 seconds per profile. All 40 runs finished without a failed request,
and each time the books showed every accepted request exactly once.

**The power changed on the way.** The first six turns ran on mains, the last two on battery, one of each version.
By our own rule such runs can't be compared, so this table ranks nobody. It only says where all four runs of one
version were ahead of all four of the other.

| Profile | Measure | One balance | Eight | Ahead in all runs |
|---|---|---:|---:|---|
| `ledger-hot`: straight to the ledger, one merchant | connections waiting for a row | 7.3 (6.2 to 7.7) | 2.9 (2.8 to 3.3) | **eight** |
| | accepted/s | 185 (135 to 264) | 415 (212 to 500) | neither |
| | p95 | 516 ms (311 to 821) | 197 ms (164 to 398) | neither |
| | bystanders p95 | 621 ms (309 to 1,207) | 373 ms (202 to 3,228) | neither |
| `ledger-fees`: one account for fees, 64 merchants | connections waiting for a row | 7.5 (7.1 to 8.1) | 2.8 (2.4 to 3.6) | **eight** |
| | accepted/s | 233 (77 to 346) | 431 (300 to 620) | neither |
| | p95 | 427 ms (266 to 1,615) | 184 ms (116 to 328) | neither |
| | bystanders p95 | 461 ms (216 to 2,673) | 239 ms (177 to 735) | neither |
| `ledger-distributed`: 64 merchants, no fee | connections waiting for a row | 0 (0 to 0) | 0 (0 to 0.1) | neither |
| | accepted/s | 449 (363 to 530) | 367 (339 to 696) | neither |
| | p95 | 173 ms (145 to 253) | 235 ms (111 to 258) | neither |
| `hot-account`: payments to one merchant | connections waiting for a row | 2.3 (1.3 to 3.4) | 0.1 (0 to 0.2) | **eight** |
| | accepted/s | 37 (29 to 106) | 37 (23 to 40) | neither |
| | p95 | 905 ms (286 to 1,305) | 966 ms (838 to 1,972) | neither |
| `many-accounts`: payments to 64 merchants | connections waiting for a row | 2.3 (1.8 to 2.9) | 0.3 (0 to 0.5) | **eight** |
| | accepted/s | 35 (16 to 102) | 21 (14 to 46) | neither |
| | p95 | 1,122 ms (328 to 2,320) | 2,037 ms (734 to 3,591) | neither |

Median, with the lowest and highest of four runs. "Connections waiting for a row" is how many of the ledger's ten
were waiting for a locked row, on average over the looks taken about once a second. Every report is in
[stage-10/parts/](stage-10/parts/), with the rest of the measures in [summary.md](stage-10/parts/summary.md).

What this says:

- **Eight balances take away most of the waiting for the row.** Straight to the ledger, about 3 of its 10
  connections wait instead of 7.
- **Whether more payments get through isn't settled.** Straight to the ledger the median is about twice as
  high, but the runs overlap.
- **Through payment-service there is no gain to see.** One busy merchant got as much through as 64 merchants,
  with one balance or eight. So here something other than the merchant's row sets the limit. We don't know what.

How far to trust it: not far, except for the waiting. The same version differed by up to a factor of 6 between
its turns. The laptop was in low power mode, and busy before the runs (load 11 to 29 on 10 cores). Containers of
other projects were running ([list](stage-10/parts/setup.json)). The count of waiting connections was
sampled in every run, but it joined the summary only after we had seen the results. So we ran it again.

### The second time, on battery throughout

Commit `d9a666d`, the same order and length, 48 runs on battery in low power mode. This time with the other
scenarios of the plan, and without the two profiles that have no busy account. No request failed, and each time
the books showed every accepted request exactly once.

| Profile | Measure | One balance | Eight | Clearly better |
|---|---|---:|---:|---|
| `ledger-hot`: straight to the ledger, one merchant | accepted/s | 288 (70 to 372) | 722 (489 to 976) | **eight** |
| | p95 | 320 ms (224 to 1,164) | 106 ms (65 to 231) | not clear |
| | bystanders p95 | 392 ms (224 to 996) | 117 ms (60 to 428) | not clear |
| | connections waiting for a row | 7.7 (7.2 to 7.9) | 2.9 (2.6 to 3.1) | **eight** |
| `ledger-fees`: one account for fees, 64 merchants | accepted/s | 220 (114 to 401) | 641 (307 to 1,004) | not clear |
| | p95 | 488 ms (175 to 652) | 123 ms (61 to 283) | not clear |
| | bystanders p95 | 982 ms (109 to 1,869) | 241 ms (79 to 350) | not clear |
| | connections waiting for a row | 7.8 (7.7 to 8.1) | 3.0 (2.8 to 3.5) | **eight** |
| `hot-account`: payments to one merchant | accepted/s | 78 (44 to 109) | 80 (42 to 129) | not clear |
| | p95 | 466 ms (361 to 780) | 442 ms (240 to 761) | not clear |
| | connections waiting for a row | 3.4 (2.7 to 4.5) | 0.2 (0.1 to 0.5) | **eight** |

The scenarios at a fixed rate, where only the time per payment counts. None of these differences is clear:

| Scenario | Balances | p50 ms | p95 ms | p99 ms | Payments/s | Errors | Postgres CPU |
|---|---|---:|---:|---:|---:|---:|---:|
| `steady`: 12 payments a second | one | 80 (28 to 2,344) | 565 (48 to 6,803) | 852 (83 to 8,511) | 12.0 | 0 | 44% |
| | eight | 33 (31 to 95) | 93 (51 to 423) | 262 (114 to 767) | 12.0 | 0 | 24% |
| `duplicates`: 10 a second, 10% of the requests sent twice | one | 45 (35 to 195) | 430 (236 to 2,166) | 637 (364 to 2,713) | 10.0 | 0 | 86% |
| | eight | 55 (31 to 100) | 198 (61 to 413) | 274 (91 to 629) | 10.1 | 0 | 58% |
| `slow-psp`: 10 a second, the PSP takes 200 ms longer | one | 261 (241 to 293) | 456 (398 to 1,539) | 571 (517 to 1,935) | 10.1 | 0 | 43% |
| | eight | 239 (229 to 343) | 298 (245 to 1,459) | 339 (274 to 1,791) | 10.0 | 0 | 21% |

Every report is in [stage-10/final/](stage-10/final/), with all measures in [summary.md](stage-10/final/summary.md).
Percentiles are medians of four runs, with the lowest and highest. Postgres CPU is a median too, and 100% means
one core.

What this says:

- **A busy merchant with eight balances takes more postings.** Straight to the ledger it was 2.5 times as many at
  the median, and every run with eight beat every run with one.
- **For the account for fees the same is likely, but not clear.** The median is almost three times as high, but
  one run with eight was slower than the best with one.
- **Payments through payment-service gain nothing that we can see,** although hardly anything waits for the
  merchant's row any more. Something else limits them on this laptop, and we don't know what.
- **Duplicates do no harm.** All 184 repeated requests got the answer of the original, and each payment was
  booked once.

How far to trust it:

- **Another project's tests started on the way.** Its database ran from the first turn on. A check of it overlapped
  the last three turns: two with eight balances, one with one. That slowed down eight more often than one, so it
  doesn't explain why eight won.
- **The first `steady` run was very slow** (p95 6.8 s), and k6 left out 57 requests because too many were still
  waiting. That was right after the start, and it has the fixed rate's only missing requests.
- **The same version still differed by up to a factor of 5** between its turns.
- **Clear results can be luck.** Without any difference, one in 35 comparisons would still look clear, and the
  summary has 23 rows.

### Waiting for a connection

Measured in the first comparison. How long a request waited on average until ledger-service got a database connection from its pool of 10:

| Profile | One balance | Eight |
|---|---:|---:|
| `many-accounts` | 0.6 ms (0.4 to 3.6) | 0.9 ms (0.2 to 2.8) |
| `hot-account` | 0.5 ms (0.3 to 1.5) | 0.2 ms (0.1 to 0.4) |
| `ledger-distributed` | 41 ms (33 to 51) | 49 ms (25 to 51) |
| `ledger-hot` | 131 ms (83 to 167) | 49 ms (40 to 124) |
| `ledger-fees` | 99 ms (62 to 386) | 46 ms (32 to 71) |

Payments hardly wait. The `ledger-` profiles do, even without a busy account, because 32 clients share 10
connections. In payment-service the median wait was at most 8 ms in every profile, and the longest 19 ms.

## Tables and indexes after the load tests

The benchmark's ledger afterwards, with 2 million entries and 675,000 transactions. The
[queries](stage-10/parts/tables.sql) and their [full output](stage-10/parts/tables.txt) are saved.

- **Balances are cheap to change.** 95% of the 2 million updates of `account_balance` needed no work on an index.
- **A posting reads through indexes only,** also when it picks one of several balances: 0.2 ms once the pages are
  in memory.
- **A page of 50 entries** from the middle of the longest statement (8,419 entries) took 1.4 ms, part of
  it read from disk.
- **The largest table is the outbox** (2.0 GB with indexes), not `entry` (463 MB).
- **Some indexes weren't used by the load,** such as those of the audit log (228 MB). They serve people who look
  something up, or keep values unique, which Postgres doesn't count as a use.
