# Stage 7 benchmark: what tenant isolation costs

How much slower is a posting now that the database checks the tenant of every row?

**Probably 15 to 20%, but this comes from a series that was cut short: 2 of 8 planned
rounds per build. Treat it as a first hint, not as a result.**

## Method

- Builds: `stage-6` is `d4bd94e` (tag `v0.6`), `stage-7` is `661f378`.
- Benchmark: `PostingStrategyBenchmark`, limited to the default strategy
  (`ORDERED_LOCKS`) in a throwaway copy of each build. 16 workers, 4,000
  transfers per run, 3 runs per scenario after a warm-up. HOT means 10 accounts,
  SPREAD 1,000.
- Planned were 8 invocations per build in the order 6-7-7-6, one at a time. The
  laptop had got so hot, mostly from the long builds before it, that the series
  was stopped after the first four.
- 2026-12-28, 16:13 to 16:15 UTC. Apple M5 laptop without a fan, 10 cores, 16
  GiB, macOS 27.3.1, Docker 29.10.1, PostgreSQL 18.6 in Testcontainers on the
  same machine, other programs open.

What a posting does in addition since Stage 7:

- one more round trip to the database each time it borrows a connection, to say
  which tenant it works for;
- the policies' condition on every row it reads or writes.

**Not included:** checking the token, the audit log and the rate limit. The
benchmark calls the posting code directly, without HTTP. The relay wasn't running
either.

## Results

Medians of the 6 runs per cell:

| Scenario | Build | Throughput (transfers/s) | p50 ms | p99 ms |
|---|---|---:|---:|---:|
| HOT | stage-6 | 2119 | 3.92 | 53.31 |
| HOT | stage-7 | 1724 | 4.83 | 63.02 |
| SPREAD | stage-6 | 4424 | 3.36 | 6.73 |
| SPREAD | stage-7 | 3805 | 3.98 | 8.08 |

Medians per invocation, each next to its neighbour in time:

| Pair | HOT stage-6 | HOT stage-7 | Change | SPREAD stage-6 | SPREAD stage-7 | Change |
|---|---:|---:|---:|---:|---:|---:|
| 1 | 2118 | 1726 | -18% | 4681 | 3890 | -17% |
| 2 | 2119 | 1700 | -20% | 4406 | 3720 | -16% |

## How far to trust this

- Both pairs agree, and the two `stage-6` invocations, first and last, are close to
  each other. So the four rounds themselves were steady.
- Two pairs are still too few. In the
  [Stage 4 benchmark](stage-4-outbox-cost.md) the first two pairs agreed as well, on
  "no difference" for HOT, and the full series then said 11% slower.
- The laptop was already warm when the series began, and it has no fan. That slows
  both builds down, but not necessarily by the same share.
- To settle it, measure both builds one after the other on the same machine, one that
  can keep its speed. The benchmark job in CI measures only one build per run, and two
  runs can land on different machines.

## Every run

```json
{"build":"stage-6","invocation":1,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":1,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.888,"throughput":2118.3,"p50Ms":3.931,"p95Ms":30.096,"p99Ms":52.597,"maxMs":102.850}
{"build":"stage-6","invocation":1,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":2,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.919,"throughput":2084.3,"p50Ms":3.999,"p95Ms":29.973,"p99Ms":50.682,"maxMs":119.020}
{"build":"stage-6","invocation":1,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":3,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.727,"throughput":2315.7,"p50Ms":3.585,"p95Ms":26.216,"p99Ms":48.164,"maxMs":133.918}
{"build":"stage-6","invocation":1,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":1,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":0.830,"throughput":4822.0,"p50Ms":3.181,"p95Ms":4.541,"p99Ms":6.081,"maxMs":9.707}
{"build":"stage-6","invocation":1,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":2,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":0.855,"throughput":4681.0,"p50Ms":3.246,"p95Ms":4.779,"p99Ms":6.458,"maxMs":12.633}
{"build":"stage-6","invocation":1,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":3,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":0.922,"throughput":4337.6,"p50Ms":3.348,"p95Ms":5.897,"p99Ms":8.629,"maxMs":19.407}
{"build":"stage-7","invocation":2,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":1,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":2.082,"throughput":1921.2,"p50Ms":4.391,"p95Ms":32.710,"p99Ms":56.560,"maxMs":107.725}
{"build":"stage-7","invocation":2,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":2,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":2.317,"throughput":1726.5,"p50Ms":4.895,"p95Ms":36.767,"p99Ms":61.851,"maxMs":97.678}
{"build":"stage-7","invocation":2,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":3,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":2.324,"throughput":1720.8,"p50Ms":4.759,"p95Ms":38.439,"p99Ms":69.478,"maxMs":143.293}
{"build":"stage-7","invocation":2,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":1,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":0.978,"throughput":4091.1,"p50Ms":3.689,"p95Ms":5.429,"p99Ms":7.540,"maxMs":14.090}
{"build":"stage-7","invocation":2,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":2,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.028,"throughput":3889.6,"p50Ms":3.848,"p95Ms":5.811,"p99Ms":8.412,"maxMs":16.701}
{"build":"stage-7","invocation":2,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":3,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.261,"throughput":3171.1,"p50Ms":4.227,"p95Ms":7.296,"p99Ms":15.758,"maxMs":119.118}
{"build":"stage-7","invocation":3,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":1,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":2.409,"throughput":1660.5,"p50Ms":4.922,"p95Ms":38.763,"p99Ms":64.199,"maxMs":109.527}
{"build":"stage-7","invocation":3,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":2,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":2.352,"throughput":1700.5,"p50Ms":4.977,"p95Ms":37.055,"p99Ms":59.917,"maxMs":97.048}
{"build":"stage-7","invocation":3,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":3,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":2.296,"throughput":1742.2,"p50Ms":4.718,"p95Ms":34.980,"p99Ms":74.924,"maxMs":168.725}
{"build":"stage-7","invocation":3,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":1,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.075,"throughput":3720.0,"p50Ms":4.104,"p95Ms":6.180,"p99Ms":7.751,"maxMs":12.557}
{"build":"stage-7","invocation":3,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":2,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.153,"throughput":3469.0,"p50Ms":4.252,"p95Ms":6.756,"p99Ms":9.240,"maxMs":38.010}
{"build":"stage-7","invocation":3,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":3,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":0.988,"throughput":4049.1,"p50Ms":3.801,"p95Ms":5.314,"p99Ms":6.446,"maxMs":10.281}
{"build":"stage-6","invocation":4,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":1,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":2.100,"throughput":1905.0,"p50Ms":4.273,"p95Ms":33.372,"p99Ms":64.928,"maxMs":121.112}
{"build":"stage-6","invocation":4,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":2,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.888,"throughput":2118.8,"p50Ms":3.902,"p95Ms":28.593,"p99Ms":58.383,"maxMs":187.771}
{"build":"stage-6","invocation":4,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":3,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.835,"throughput":2179.4,"p50Ms":3.852,"p95Ms":28.135,"p99Ms":54.016,"maxMs":92.808}
{"build":"stage-6","invocation":4,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":1,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":0.908,"throughput":4405.9,"p50Ms":3.471,"p95Ms":5.004,"p99Ms":6.346,"maxMs":8.826}
{"build":"stage-6","invocation":4,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":2,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":0.900,"throughput":4442.6,"p50Ms":3.369,"p95Ms":5.193,"p99Ms":7.004,"maxMs":15.879}
{"build":"stage-6","invocation":4,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":3,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":0.985,"throughput":4062.2,"p50Ms":3.503,"p95Ms":6.236,"p99Ms":11.020,"maxMs":40.985}
```
