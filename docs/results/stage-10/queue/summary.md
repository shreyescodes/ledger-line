| Profile | Measure | off | on | Better |
|---|---|---:|---:|---|
| `hot-account` | accepted/s | 96 (86 to 114) | 78 (74 to 88) | not clear |
| `hot-account` | p95 ms | 304 (266 to 358) | 419 (411 to 442) | off |
| `ledger-distributed` | accepted/s | 619 (449 to 808) | 727 (537 to 753) | not clear |
| `ledger-distributed` | p95 ms | 130 (101 to 176) | 106 (103 to 171) | not clear |
| `ledger-distributed` | bystanders p95 ms | 235 (133 to 375) | 190 (132 to 295) | not clear |
| `ledger-hot` | accepted/s | 293 (216 to 389) | 302 (123 to 332) | not clear |
| `ledger-hot` | p95 ms | 308 (203 to 421) | 245 (184 to 661) | not clear |
| `ledger-hot` | bystanders p95 ms | 352 (138 to 559) | 23 (19 to 88) | on |
| `ledger-fees` | accepted/s | 348 (286 to 421) | 332 (270 to 344) | not clear |
| `ledger-fees` | p95 ms | 250 (192 to 328) | 175 (163 to 320) | not clear |
| `ledger-fees` | bystanders p95 ms | 240 (159 to 341) | 25 (12 to 73) | on |

Median, and lowest to highest, of at least 4 runs. A version counts as better only if all its runs beat all runs of the other, and with at least 4 runs each.
Runs with failed requests: 0. Requests not sent in time: 0. Runs whose books don't match the accepted requests: 0.
Power: battery, low power mode on.
