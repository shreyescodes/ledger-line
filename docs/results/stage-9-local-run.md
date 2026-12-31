# Stage 9 acceptance run

The browser smoke test uses the local Compose stack and a fresh tenant seeded
through the service APIs. The test opens a real Keycloak login, checks for an
S256 authorization request, and waits for a live SSE snapshot. It then opens
the payment's saved saga and ledger entries and follows an account link to the
ledger explorer.

The test applies a mock PSP fault, sends five concurrent copies of one
transfer, and checks the response breakdown and the ledger for one posting.
It resets the simulator, resolves the seeded settlement mismatch through
the dashboard, verifies the selected tenant's books, and checks that the
resilience panel receives a PSP breaker reading.

Java integration tests exercise an update on a stream that is already
open, cross-tenant isolation, and the operator scope, role and demo flag
checks. Vitest checks the timeline order, the balance display and the
invariant report.

## Environment

Local macOS 27.3.1 on arm64, Temurin 25.0.5, Docker 29.10.2 on aarch64,
Node.js 26.13.1, PostgreSQL 18.6, Keycloak 26.8.2 and Chromium from
Playwright 1.66.1. The services use the images pinned in Compose.

## Command output

`npm run generate`, `npm run format:check`, `npm run lint`, `npm run build`,
`npm test`, and `npm audit --omit=dev` ran in `web/ops-dashboard`. Excerpts:

```text
All matched files use Prettier code style!
✓ 750 modules transformed.
Test Files  1 passed (1)
     Tests  6 passed (6)
found 0 vulnerabilities
```

`DASHBOARD_CHAOS_ENABLED=true docker compose -f infra/compose/compose.yaml up -d --build --wait`
with the local service jars, followed by `npm run test:e2e`:

```text
Running 1 test using 1 worker
  ✓  1 e2e/demo.spec.ts:23:1 › an operator follows a live payment, checks the books, and resolves a settlement break (7.0s)
  1 passed (13.4s)
```

The Java module checks ran from a separate checkout with
`./gradlew --max-workers=2 :services:payment-service:build :services:mock-psp:build :libs:security:build :libs:test-support:build`.
Excerpts:

```text
DashboardIntegrationTest > feedStartsWithARecentSnapshotAndStreamsNewPaymentsForThisTenant() PASSED
DashboardIntegrationTest > chaosNeedsAnOperatorRoleAndASeparateServerFlag() PASSED
EndpointSecurityIntegrationTest > everyEndpointHasARule() PASSED
PaymentApiIntegrationTest > recentPaymentsArePagedWithoutShowingAnotherTenant() PASSED
PaymentApiIntegrationTest > recentPaymentsRequireTheReadScope() PASSED
BUILD SUCCESSFUL in 2m 50s
```

`make smoke` with dashboard chaos disabled passed on retry. The first
attempt found temporary Prometheus rule evaluation errors during concurrent
Java tests. The retry verified Kafka delivery, tenant isolation,
reconciliation, Prometheus rules, Grafana and Tempo.

```text
ok    prometheus knows our rules: 19 alerts, 0 broken rules
ok    every chart has data: 100 queries
SMOKE TEST PASSED
```

The initial repository-wide Gradle run was interrupted after failures,
including a JVM archive read error during overlapping builds and an
assertion in the PSP restart scenario. An isolated checkout completed
the affected module builds and passed the PSP restart test on its own:

```text
PspFailureTest > paymentsWaitWhileThePspIsDown() PASSED
BUILD SUCCESSFUL in 29s
```

## Review, later the same day

`./gradlew --max-workers=2 build` ran twice on the same laptop, on the branch of Stage 10 and with the
local stack beside it: as the stages were (1082 tests, no failures, 7m 36s), and with the two fixes in
payment-service. The nginx image isn't part of this build.

```text
BUILD SUCCESSFUL in 8m 5s
108 classes (30 run now), 1083 tests, 0 failures, 0 errors, 0 skipped
```

The other classes came from Gradle's cache, because nothing they depend on had changed. The review found:

| Found | Shown by | Now |
| --- | --- | --- |
| The dashboard's server passed on `/api/payment/v1/../actuator/prometheus`: 187 KB of metrics without a token | `curl --path-as-is` | `404`, checked by the smoke test |
| Its image had 42 high findings with a fix, 29 of them in npm. The image scan in CI would have failed | Trivy 0.76.2 | nginx instead of `vite preview`: no findings, 35 MB instead of 669 MB |
| The live feed counted as a slow request. One open dashboard next to 30 payments a minute fired `SloBurns`, which pages somebody | `promtool test rules` with that traffic | not counted, `DashboardIntegrationTest` |
| `V12` added an index that `UNIQUE (tenant_id, id)` already is | `EXPLAIN` | dropped by `V13` |

The browser demo passed against the new image, with the services of the first run:

```text
  ✓  1 e2e/demo.spec.ts:23:1 › an operator follows a live payment, checks the books, and resolves a settlement break (5.8s)
  1 passed (9.9s)
```

Not checked: the smoke test as a whole with the new image, and CI, which hasn't seen this stage yet.
Nothing notices yet when a service's answers and `openapi.yaml` drift apart. On this day they matched for
seven of the read endpoints.
