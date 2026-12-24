# Stage 4 benchmark: what the outbox costs

How much slower is a posting now that it also writes its events to the outbox?

**Roughly 10 to 15%, both with a few hot accounts and with many. This laptop is
too noisy to say it more precisely.**

## Method

- Builds: `stage-3` is `3765875` (tag `v0.3`), `stage-4` is `dedfcfa`.
- Benchmark: `PostingStrategyBenchmark`, limited to the default strategy
  (`ORDERED_LOCKS`) in a throwaway copy of each build. 16 workers, 4,000
  transfers per run, 3 runs per scenario after a warm-up. HOT means 10 accounts,
  SPREAD 1,000.
- 8 invocations per build, one at a time, in the order 3-4-4-3, so that a slow
  phase of the machine hits both builds.
- 2026-12-24, 14:54 to 15:01 UTC. Apple M5 laptop without a fan, 10 cores, 16
  GiB, macOS 27.3.1, Docker 29.10.1, PostgreSQL 18.6 in Testcontainers on the
  same machine, other programs open.

**The relay was not running**, because the benchmark has no Kafka. Its load on
the database comes on top.

## Results

Medians of all 24 runs per cell:

| Scenario | Build | Throughput (transfers/s) | p50 ms | p99 ms |
|---|---|---:|---:|---:|
| HOT | stage-3 | 2092 | 3.99 | 51.56 |
| HOT | stage-4 | 1808 | 4.55 | 58.14 |
| SPREAD | stage-3 | 4612 | 3.23 | 7.07 |
| SPREAD | stage-4 | 4013 | 3.77 | 7.89 |

Medians per invocation, each next to its neighbour in time:

| Pair | HOT stage-3 | HOT stage-4 | Change | SPREAD stage-3 | SPREAD stage-4 | Change |
|---|---:|---:|---:|---:|---:|---:|
| 1 | 2066 | 2043 | -1% | 5390 | 4548 | -16% |
| 2 | 2118 | 2072 | -2% | 4422 | 4408 | -0% |
| 3 | 2700 | 2065 | -23% | 5389 | 4755 | -12% |
| 4 | 2290 | 2126 | -7% | 4738 | 4741 | +0% |
| 5 | 2331 | 1585 | -32% | 4761 | 2719 | -43% |
| 6 | 1953 | 1763 | -10% | 4604 | 3819 | -17% |
| 7 | 1897 | 1662 | -12% | 4375 | 3721 | -15% |
| 8 | 1963 | 1666 | -15% | 4546 | 3723 | -18% |

Median change of the pairs: -11% (HOT) and -15% (SPREAD).

## How far to trust this

- The direction is clear: no pair got faster, apart from differences that round
  to 0%.
- The size isn't. Pairs differ by up to 40 percentage points, and both builds
  got slower as the session went on.
- An earlier session on the same day (6 runs per cell) showed 18% less throughput
  for HOT and no difference for SPREAD. Its raw output was lost in a restart, so
  it isn't counted here. The first two pairs above, taken alone, would have said
  "no difference" for HOT. Six runs were too few either way.
- Don't compare these numbers with the Stage 2 benchmark, which ran on another
  machine. A CI run of the benchmark (label the pull request `benchmark`) would
  give comparable ones.

## Every run

```json
{"build":"stage-3","invocation":1,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":1,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":2.166,"throughput":1846.8,"p50Ms":4.580,"p95Ms":33.398,"p99Ms":56.479,"maxMs":119.146}
{"build":"stage-3","invocation":1,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":2,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.936,"throughput":2065.8,"p50Ms":4.015,"p95Ms":31.530,"p99Ms":54.383,"maxMs":95.971}
{"build":"stage-3","invocation":1,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":3,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.857,"throughput":2154.0,"p50Ms":3.935,"p95Ms":29.216,"p99Ms":48.882,"maxMs":105.250}
{"build":"stage-3","invocation":1,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":1,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":0.893,"throughput":4477.3,"p50Ms":3.314,"p95Ms":5.652,"p99Ms":7.904,"maxMs":14.163}
{"build":"stage-3","invocation":1,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":2,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":0.742,"throughput":5390.5,"p50Ms":2.788,"p95Ms":4.206,"p99Ms":6.121,"maxMs":11.403}
{"build":"stage-3","invocation":1,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":3,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":0.733,"throughput":5457.6,"p50Ms":2.803,"p95Ms":4.115,"p99Ms":5.246,"maxMs":8.281}
{"build":"stage-4","invocation":1,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":1,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":2.208,"throughput":1811.3,"p50Ms":4.484,"p95Ms":34.523,"p99Ms":61.330,"maxMs":141.777}
{"build":"stage-4","invocation":1,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":2,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.958,"throughput":2043.2,"p50Ms":4.182,"p95Ms":31.517,"p99Ms":53.724,"maxMs":99.937}
{"build":"stage-4","invocation":1,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":3,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.919,"throughput":2084.1,"p50Ms":4.251,"p95Ms":28.666,"p99Ms":47.057,"maxMs":88.392}
{"build":"stage-4","invocation":1,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":1,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":0.886,"throughput":4515.9,"p50Ms":3.335,"p95Ms":4.961,"p99Ms":6.981,"maxMs":10.867}
{"build":"stage-4","invocation":1,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":2,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":0.852,"throughput":4693.3,"p50Ms":3.221,"p95Ms":4.826,"p99Ms":6.826,"maxMs":20.095}
{"build":"stage-4","invocation":1,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":3,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":0.880,"throughput":4548.0,"p50Ms":3.368,"p95Ms":4.825,"p99Ms":6.145,"maxMs":11.785}
{"build":"stage-4","invocation":2,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":1,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":2.013,"throughput":1987.3,"p50Ms":4.230,"p95Ms":34.011,"p99Ms":54.244,"maxMs":85.753}
{"build":"stage-4","invocation":2,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":2,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.931,"throughput":2071.5,"p50Ms":4.227,"p95Ms":27.773,"p99Ms":55.692,"maxMs":135.259}
{"build":"stage-4","invocation":2,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":3,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.780,"throughput":2246.7,"p50Ms":3.775,"p95Ms":27.604,"p99Ms":47.991,"maxMs":102.510}
{"build":"stage-4","invocation":2,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":1,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":0.842,"throughput":4752.9,"p50Ms":3.217,"p95Ms":4.566,"p99Ms":5.778,"maxMs":18.767}
{"build":"stage-4","invocation":2,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":2,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":0.907,"throughput":4408.3,"p50Ms":3.413,"p95Ms":5.214,"p99Ms":7.188,"maxMs":18.606}
{"build":"stage-4","invocation":2,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":3,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":0.964,"throughput":4149.2,"p50Ms":3.636,"p95Ms":5.481,"p99Ms":7.732,"maxMs":27.445}
{"build":"stage-3","invocation":2,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":1,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.956,"throughput":2044.5,"p50Ms":4.245,"p95Ms":27.611,"p99Ms":51.189,"maxMs":107.551}
{"build":"stage-3","invocation":2,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":2,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.888,"throughput":2118.4,"p50Ms":4.025,"p95Ms":29.485,"p99Ms":49.616,"maxMs":173.163}
{"build":"stage-3","invocation":2,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":3,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.742,"throughput":2295.9,"p50Ms":3.539,"p95Ms":27.783,"p99Ms":51.930,"maxMs":107.054}
{"build":"stage-3","invocation":2,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":1,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":0.905,"throughput":4421.6,"p50Ms":3.466,"p95Ms":5.214,"p99Ms":6.874,"maxMs":10.864}
{"build":"stage-3","invocation":2,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":2,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":0.829,"throughput":4823.7,"p50Ms":3.178,"p95Ms":4.679,"p99Ms":5.806,"maxMs":8.044}
{"build":"stage-3","invocation":2,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":3,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":2.168,"throughput":1844.7,"p50Ms":7.436,"p95Ms":17.643,"p99Ms":27.564,"maxMs":43.264}
{"build":"stage-3","invocation":3,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":1,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.534,"throughput":2606.7,"p50Ms":3.348,"p95Ms":23.648,"p99Ms":38.538,"maxMs":112.115}
{"build":"stage-3","invocation":3,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":2,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.482,"throughput":2699.5,"p50Ms":3.204,"p95Ms":21.679,"p99Ms":42.370,"maxMs":81.372}
{"build":"stage-3","invocation":3,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":3,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.405,"throughput":2847.1,"p50Ms":3.008,"p95Ms":20.466,"p99Ms":38.137,"maxMs":98.217}
{"build":"stage-3","invocation":3,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":1,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":0.742,"throughput":5389.2,"p50Ms":2.692,"p95Ms":4.627,"p99Ms":6.906,"maxMs":14.420}
{"build":"stage-3","invocation":3,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":2,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":0.725,"throughput":5518.4,"p50Ms":2.678,"p95Ms":4.398,"p99Ms":7.067,"maxMs":10.614}
{"build":"stage-3","invocation":3,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":3,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":0.797,"throughput":5019.1,"p50Ms":2.888,"p95Ms":4.934,"p99Ms":8.896,"maxMs":18.241}
{"build":"stage-4","invocation":3,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":1,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.990,"throughput":2010.3,"p50Ms":4.356,"p95Ms":30.112,"p99Ms":53.806,"maxMs":91.764}
{"build":"stage-4","invocation":3,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":2,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.937,"throughput":2065.3,"p50Ms":3.998,"p95Ms":29.797,"p99Ms":56.446,"maxMs":112.223}
{"build":"stage-4","invocation":3,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":3,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.748,"throughput":2287.9,"p50Ms":3.591,"p95Ms":27.341,"p99Ms":45.317,"maxMs":108.879}
{"build":"stage-4","invocation":3,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":1,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":0.841,"throughput":4754.6,"p50Ms":3.174,"p95Ms":4.711,"p99Ms":6.486,"maxMs":13.350}
{"build":"stage-4","invocation":3,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":2,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":0.865,"throughput":4626.8,"p50Ms":3.284,"p95Ms":4.923,"p99Ms":5.984,"maxMs":8.729}
{"build":"stage-4","invocation":3,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":3,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":0.831,"throughput":4815.3,"p50Ms":3.173,"p95Ms":4.495,"p99Ms":6.259,"maxMs":12.986}
{"build":"stage-4","invocation":4,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":1,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.995,"throughput":2004.6,"p50Ms":4.369,"p95Ms":28.202,"p99Ms":48.563,"maxMs":153.444}
{"build":"stage-4","invocation":4,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":2,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.882,"throughput":2125.5,"p50Ms":3.707,"p95Ms":31.060,"p99Ms":54.629,"maxMs":119.264}
{"build":"stage-4","invocation":4,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":3,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.748,"throughput":2288.0,"p50Ms":3.765,"p95Ms":26.752,"p99Ms":47.495,"maxMs":90.798}
{"build":"stage-4","invocation":4,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":1,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":0.844,"throughput":4740.7,"p50Ms":3.226,"p95Ms":4.704,"p99Ms":5.876,"maxMs":9.431}
{"build":"stage-4","invocation":4,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":2,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":0.830,"throughput":4820.0,"p50Ms":3.174,"p95Ms":4.471,"p99Ms":5.828,"maxMs":7.936}
{"build":"stage-4","invocation":4,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":3,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":0.859,"throughput":4657.8,"p50Ms":3.265,"p95Ms":4.812,"p99Ms":6.114,"maxMs":8.325}
{"build":"stage-3","invocation":4,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":1,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.794,"throughput":2229.4,"p50Ms":3.782,"p95Ms":26.520,"p99Ms":46.016,"maxMs":130.247}
{"build":"stage-3","invocation":4,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":2,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.681,"throughput":2379.1,"p50Ms":3.563,"p95Ms":27.598,"p99Ms":43.903,"maxMs":86.008}
{"build":"stage-3","invocation":4,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":3,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.747,"throughput":2289.6,"p50Ms":3.625,"p95Ms":28.939,"p99Ms":52.755,"maxMs":117.238}
{"build":"stage-3","invocation":4,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":1,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":0.844,"throughput":4738.1,"p50Ms":3.163,"p95Ms":4.865,"p99Ms":7.122,"maxMs":17.929}
{"build":"stage-3","invocation":4,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":2,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":0.755,"throughput":5301.3,"p50Ms":2.865,"p95Ms":4.277,"p99Ms":5.715,"maxMs":13.113}
{"build":"stage-3","invocation":4,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":3,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":0.866,"throughput":4619.3,"p50Ms":3.148,"p95Ms":5.563,"p99Ms":7.312,"maxMs":15.880}
{"build":"stage-3","invocation":5,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":1,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.721,"throughput":2324.4,"p50Ms":3.659,"p95Ms":24.423,"p99Ms":41.308,"maxMs":84.289}
{"build":"stage-3","invocation":5,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":2,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.716,"throughput":2331.4,"p50Ms":3.614,"p95Ms":26.128,"p99Ms":48.840,"maxMs":110.960}
{"build":"stage-3","invocation":5,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":3,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.672,"throughput":2392.3,"p50Ms":3.370,"p95Ms":26.628,"p99Ms":47.789,"maxMs":94.234}
{"build":"stage-3","invocation":5,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":1,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":0.783,"throughput":5111.6,"p50Ms":2.913,"p95Ms":4.533,"p99Ms":8.075,"maxMs":17.056}
{"build":"stage-3","invocation":5,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":2,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":0.900,"throughput":4443.5,"p50Ms":3.103,"p95Ms":6.372,"p99Ms":9.527,"maxMs":29.953}
{"build":"stage-3","invocation":5,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":3,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":0.840,"throughput":4760.7,"p50Ms":3.047,"p95Ms":5.301,"p99Ms":8.151,"maxMs":21.858}
{"build":"stage-4","invocation":5,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":1,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":2.524,"throughput":1585.0,"p50Ms":5.157,"p95Ms":39.571,"p99Ms":71.886,"maxMs":169.577}
{"build":"stage-4","invocation":5,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":2,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":2.713,"throughput":1474.3,"p50Ms":5.498,"p95Ms":42.698,"p99Ms":77.077,"maxMs":154.827}
{"build":"stage-4","invocation":5,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":3,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":2.223,"throughput":1799.2,"p50Ms":4.618,"p95Ms":33.922,"p99Ms":63.059,"maxMs":116.571}
{"build":"stage-4","invocation":5,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":1,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.471,"throughput":2719.2,"p50Ms":5.355,"p95Ms":9.640,"p99Ms":13.454,"maxMs":32.079}
{"build":"stage-4","invocation":5,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":2,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":2.500,"throughput":1600.2,"p50Ms":7.185,"p95Ms":19.941,"p99Ms":62.624,"maxMs":284.090}
{"build":"stage-4","invocation":5,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":3,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.140,"throughput":3508.7,"p50Ms":4.128,"p95Ms":7.566,"p99Ms":11.148,"maxMs":21.018}
{"build":"stage-4","invocation":6,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":1,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":2.629,"throughput":1521.2,"p50Ms":5.451,"p95Ms":41.218,"p99Ms":69.640,"maxMs":152.578}
{"build":"stage-4","invocation":6,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":2,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":2.269,"throughput":1763.1,"p50Ms":4.818,"p95Ms":36.176,"p99Ms":57.556,"maxMs":159.901}
{"build":"stage-4","invocation":6,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":3,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":2.216,"throughput":1805.3,"p50Ms":4.706,"p95Ms":34.765,"p99Ms":58.717,"maxMs":123.792}
{"build":"stage-4","invocation":6,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":1,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.032,"throughput":3877.6,"p50Ms":3.896,"p95Ms":5.965,"p99Ms":8.564,"maxMs":18.414}
{"build":"stage-4","invocation":6,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":2,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.119,"throughput":3575.7,"p50Ms":4.223,"p95Ms":6.351,"p99Ms":8.859,"maxMs":22.192}
{"build":"stage-4","invocation":6,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":3,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.047,"throughput":3819.3,"p50Ms":3.964,"p95Ms":6.146,"p99Ms":8.131,"maxMs":12.724}
{"build":"stage-3","invocation":6,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":1,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":2.217,"throughput":1804.5,"p50Ms":4.601,"p95Ms":35.399,"p99Ms":54.975,"maxMs":109.744}
{"build":"stage-3","invocation":6,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":2,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":2.048,"throughput":1953.1,"p50Ms":4.476,"p95Ms":31.790,"p99Ms":57.221,"maxMs":118.119}
{"build":"stage-3","invocation":6,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":3,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.997,"throughput":2002.8,"p50Ms":3.967,"p95Ms":32.688,"p99Ms":64.198,"maxMs":127.659}
{"build":"stage-3","invocation":6,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":1,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":0.869,"throughput":4603.7,"p50Ms":3.343,"p95Ms":4.717,"p99Ms":6.165,"maxMs":10.436}
{"build":"stage-3","invocation":6,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":2,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":0.859,"throughput":4658.0,"p50Ms":3.287,"p95Ms":4.983,"p99Ms":6.811,"maxMs":14.382}
{"build":"stage-3","invocation":6,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":3,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":0.892,"throughput":4483.2,"p50Ms":3.290,"p95Ms":5.124,"p99Ms":7.718,"maxMs":22.228}
{"build":"stage-3","invocation":7,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":1,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":2.203,"throughput":1815.5,"p50Ms":4.667,"p95Ms":35.333,"p99Ms":56.642,"maxMs":117.023}
{"build":"stage-3","invocation":7,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":2,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":2.109,"throughput":1897.0,"p50Ms":4.540,"p95Ms":32.354,"p99Ms":57.980,"maxMs":97.418}
{"build":"stage-3","invocation":7,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":3,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.972,"throughput":2027.9,"p50Ms":4.240,"p95Ms":31.918,"p99Ms":49.207,"maxMs":115.010}
{"build":"stage-3","invocation":7,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":1,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":0.941,"throughput":4252.7,"p50Ms":3.566,"p95Ms":5.307,"p99Ms":7.077,"maxMs":11.087}
{"build":"stage-3","invocation":7,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":2,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":0.914,"throughput":4374.9,"p50Ms":3.462,"p95Ms":5.407,"p99Ms":7.275,"maxMs":15.767}
{"build":"stage-3","invocation":7,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":3,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":0.906,"throughput":4415.9,"p50Ms":3.433,"p95Ms":5.090,"p99Ms":6.674,"maxMs":12.089}
{"build":"stage-4","invocation":7,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":1,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":2.672,"throughput":1497.0,"p50Ms":5.600,"p95Ms":43.966,"p99Ms":68.861,"maxMs":125.040}
{"build":"stage-4","invocation":7,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":2,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":2.406,"throughput":1662.3,"p50Ms":5.073,"p95Ms":34.698,"p99Ms":69.436,"maxMs":130.694}
{"build":"stage-4","invocation":7,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":3,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":2.307,"throughput":1733.6,"p50Ms":4.724,"p95Ms":34.760,"p99Ms":69.361,"maxMs":184.235}
{"build":"stage-4","invocation":7,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":1,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.075,"throughput":3720.7,"p50Ms":4.098,"p95Ms":6.436,"p99Ms":8.629,"maxMs":12.136}
{"build":"stage-4","invocation":7,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":2,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.049,"throughput":3813.9,"p50Ms":4.030,"p95Ms":5.825,"p99Ms":8.177,"maxMs":12.622}
{"build":"stage-4","invocation":7,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":3,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.080,"throughput":3705.2,"p50Ms":4.054,"p95Ms":6.308,"p99Ms":9.069,"maxMs":24.232}
{"build":"stage-4","invocation":8,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":1,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":2.628,"throughput":1522.2,"p50Ms":5.380,"p95Ms":44.569,"p99Ms":74.117,"maxMs":157.113}
{"build":"stage-4","invocation":8,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":2,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":2.401,"throughput":1666.1,"p50Ms":4.994,"p95Ms":37.748,"p99Ms":72.302,"maxMs":162.444}
{"build":"stage-4","invocation":8,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":3,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":2.383,"throughput":1678.6,"p50Ms":5.239,"p95Ms":34.146,"p99Ms":67.120,"maxMs":173.035}
{"build":"stage-4","invocation":8,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":1,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.092,"throughput":3662.5,"p50Ms":4.212,"p95Ms":6.284,"p99Ms":8.039,"maxMs":14.467}
{"build":"stage-4","invocation":8,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":2,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.056,"throughput":3786.4,"p50Ms":3.987,"p95Ms":6.045,"p99Ms":8.850,"maxMs":20.306}
{"build":"stage-4","invocation":8,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":3,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.074,"throughput":3723.1,"p50Ms":4.086,"p95Ms":6.359,"p99Ms":8.727,"maxMs":20.749}
{"build":"stage-3","invocation":8,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":1,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":2.205,"throughput":1814.4,"p50Ms":4.820,"p95Ms":32.677,"p99Ms":60.385,"maxMs":142.143}
{"build":"stage-3","invocation":8,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":2,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":2.038,"throughput":1962.9,"p50Ms":4.288,"p95Ms":32.139,"p99Ms":53.003,"maxMs":159.409}
{"build":"stage-3","invocation":8,"strategy":"ORDERED_LOCKS","scenario":"HOT","repetition":3,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":1.980,"throughput":2019.9,"p50Ms":4.085,"p95Ms":30.594,"p99Ms":56.363,"maxMs":131.693}
{"build":"stage-3","invocation":8,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":1,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":0.900,"throughput":4446.1,"p50Ms":3.386,"p95Ms":5.212,"p99Ms":6.847,"maxMs":13.978}
{"build":"stage-3","invocation":8,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":2,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":0.876,"throughput":4564.8,"p50Ms":3.379,"p95Ms":4.923,"p99Ms":6.514,"maxMs":11.215}
{"build":"stage-3","invocation":8,"strategy":"ORDERED_LOCKS","scenario":"SPREAD","repetition":3,"transfers":4000,"posted":4000,"rejected":0,"gaveUp":0,"retries":0,"seconds":0.880,"throughput":4546.0,"p50Ms":3.323,"p95Ms":5.180,"p99Ms":7.119,"maxMs":13.065}
```
