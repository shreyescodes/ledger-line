# Stage 7 acceptance run: CI on `main`

The same criteria as in the [local run](stage-7-local-run.md), on GitHub's
machines and on the merged code. Excerpts are copied from the run's logs and
JUnit reports, trimmed but not edited. This is a correctness run, not a
performance measurement.

## Run

- Run: https://github.com/shreyescodes/ledger-line/actions/runs/52339004845
- Commit: `72c1cb4c9709d66eafb99cd2baf73b52c89a8e46` (`main`, tagged `v0.7`)
- Started: 2026-12-28T16:39:46Z, finished: 2026-12-28T16:50:56Z (UTC)
- Result: **success**. 81 test classes, 832 tests, 0 skipped, 0 failures, 0 errors

| Job | Result |
|---|---|
| Build and test | success |
| Dependency, secret and config scan | success |
| Local stack smoke test | success |
| Image scan (all five services) | success |
| Posting strategy benchmark | skipped |

## Acceptance: a buggy query finds only the caller's rows

All of these passed. The local run explains what each of them tries.

| Tests | Number |
|---|---:|
| `BuggyQueryIntegrationTest`, over HTTP in ledger-service | 2 |
| `TenantIsolationIntegrationTest` in ledger-service | 4 |
| `TenantIsolationIntegrationTest` in payment-service | 24 |
| `TenantIsolationIntegrationTest` in reconciliation-service | 16 |
| `TenantIsolationIntegrationTest` in notification-service | 7 |
| `TenantIsolationIntegrationTest` in `libs/tenancy` | 12 |

## Smoke test of the local stack

With real tokens from Keycloak. The lines about this stage:

```text
ok    tokens keep tenants and services apart: own token 200, no token 401, another tenant's 404, another tenant's with our id 403, own token at the ledger 401
ok    the audit log has each payment once, asked for by smoke-3c254338-f4d8-4c07-9da2-d58d58ce2526
ok    a tenant that sends 300 requests at once is slowed down: 125 x 200, 175 x 429
SMOKE TEST PASSED
```
