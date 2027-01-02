| Profile | Measure | one | eight | Better |
|---|---|---:|---:|---|
| `steady` | p95 ms | 565 (48 to 6,803) | 93 (51 to 423) | not clear |
| `steady` | wait for a connection ms | 0.1 (0.0 to 175) | 0.0 (0.0 to 0.1) | not clear |
| `steady` | connections waiting for a row | 0.1 (0.0 to 2.2) | 0.0 (0.0 to 0.0) | not clear |
| `duplicates` | p95 ms | 430 (236 to 2,166) | 198 (61 to 413) | not clear |
| `duplicates` | wait for a connection ms | 0.1 (0.0 to 1.3) | 0.0 (0.0 to 0.1) | not clear |
| `duplicates` | connections waiting for a row | 0.0 (0.0 to 0.0) | 0.0 (0.0 to 0.0) | not clear |
| `slow-psp` | p95 ms | 456 (398 to 1,539) | 298 (245 to 1,459) | not clear |
| `slow-psp` | wait for a connection ms | 0.1 (0.0 to 0.2) | 0.0 (0.0 to 0.2) | not clear |
| `slow-psp` | connections waiting for a row | 0.0 (0.0 to 0.0) | 0.0 (0.0 to 0.0) | not clear |
| `hot-account` | accepted/s | 78 (44 to 109) | 80 (42 to 129) | not clear |
| `hot-account` | p95 ms | 466 (361 to 780) | 442 (240 to 761) | not clear |
| `hot-account` | wait for a connection ms | 0.5 (0.2 to 1.0) | 0.0 (0.0 to 0.1) | eight |
| `hot-account` | connections waiting for a row | 3.4 (2.7 to 4.5) | 0.2 (0.1 to 0.5) | eight |
| `ledger-hot` | accepted/s | 288 (70 to 372) | 722 (489 to 976) | eight |
| `ledger-hot` | p95 ms | 320 (224 to 1,164) | 106 (65 to 231) | not clear |
| `ledger-hot` | bystanders p95 ms | 392 (224 to 996) | 117 (60 to 428) | not clear |
| `ledger-hot` | wait for a connection ms | 80 (59 to 322) | 28 (20 to 41) | eight |
| `ledger-hot` | connections waiting for a row | 7.7 (7.2 to 7.9) | 2.9 (2.6 to 3.1) | eight |
| `ledger-fees` | accepted/s | 220 (114 to 401) | 641 (307 to 1,004) | not clear |
| `ledger-fees` | p95 ms | 488 (175 to 652) | 123 (61 to 283) | not clear |
| `ledger-fees` | bystanders p95 ms | 982 (109 to 1,869) | 241 (79 to 350) | not clear |
| `ledger-fees` | wait for a connection ms | 123 (53 to 206) | 31 (20 to 64) | not clear |
| `ledger-fees` | connections waiting for a row | 7.8 (7.7 to 8.1) | 3.0 (2.8 to 3.5) | eight |

Median, and lowest to highest, of at least 4 runs. A version counts as better only if all its runs beat all runs of the other, and with at least 4 runs each.
Runs with failed requests: 0. Requests not sent in time: 57. Runs whose books don't match the accepted requests: 0.
Power: battery, low power mode on.
Load of the computer before the runs: one 14 (9 to 20), eight 11 (5 to 20).
**Started meanwhile, so the runs were disturbed: frontdesk-agent-postgres-1, frontdesk-check-frontdesk-slots.b2nanyqc.**
