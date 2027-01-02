| Profile | Measure | one | eight | Better |
|---|---|---:|---:|---|
| `many-accounts` | accepted/s | 35 (16 to 102) | 21 (14 to 46) | not clear |
| `many-accounts` | p95 ms | 1,122 (328 to 2,320) | 2,037 (734 to 3,591) | not clear |
| `many-accounts` | wait for a connection ms | 0.6 (0.4 to 3.6) | 0.9 (0.2 to 2.8) | not clear |
| `many-accounts` | connections waiting for a row | 2.3 (1.8 to 2.9) | 0.3 (0.0 to 0.5) | eight |
| `hot-account` | accepted/s | 37 (29 to 106) | 37 (23 to 40) | not clear |
| `hot-account` | p95 ms | 905 (286 to 1,305) | 966 (838 to 1,972) | not clear |
| `hot-account` | wait for a connection ms | 0.5 (0.3 to 1.5) | 0.2 (0.1 to 0.4) | not clear |
| `hot-account` | connections waiting for a row | 2.3 (1.3 to 3.4) | 0.1 (0.0 to 0.2) | eight |
| `ledger-distributed` | accepted/s | 449 (363 to 530) | 367 (339 to 696) | not clear |
| `ledger-distributed` | p95 ms | 173 (145 to 253) | 235 (111 to 258) | not clear |
| `ledger-distributed` | bystanders p95 ms | 451 (185 to 816) | 352 (153 to 434) | not clear |
| `ledger-distributed` | wait for a connection ms | 41 (33 to 51) | 49 (25 to 51) | not clear |
| `ledger-distributed` | connections waiting for a row | 0.0 (0.0 to 0.0) | 0.0 (0.0 to 0.1) | not clear |
| `ledger-hot` | accepted/s | 185 (135 to 264) | 415 (212 to 500) | not clear |
| `ledger-hot` | p95 ms | 516 (311 to 821) | 197 (164 to 398) | not clear |
| `ledger-hot` | bystanders p95 ms | 621 (309 to 1,207) | 373 (202 to 3,228) | not clear |
| `ledger-hot` | wait for a connection ms | 131 (83 to 167) | 49 (40 to 124) | not clear |
| `ledger-hot` | connections waiting for a row | 7.3 (6.2 to 7.7) | 2.9 (2.8 to 3.3) | eight |
| `ledger-fees` | accepted/s | 233 (77 to 346) | 431 (300 to 620) | not clear |
| `ledger-fees` | p95 ms | 427 (266 to 1,615) | 184 (116 to 328) | not clear |
| `ledger-fees` | bystanders p95 ms | 461 (216 to 2,673) | 239 (177 to 735) | not clear |
| `ledger-fees` | wait for a connection ms | 99 (62 to 386) | 46 (32 to 71) | not clear |
| `ledger-fees` | connections waiting for a row | 7.5 (7.1 to 8.1) | 2.8 (2.4 to 3.6) | eight |

Median, and lowest to highest, of at least 4 runs. A version counts as better only if all its runs beat all runs of the other, and with at least 4 runs each.
Runs with failed requests: 0. Requests not sent in time: 0. Runs whose books don't match the accepted requests: 0.
**The power changed on the way (battery, low power mode on; mains, low power mode on), so the runs can't be compared.**
Load of the computer before the runs: one 15 (11 to 20), eight 17 (15 to 29).
