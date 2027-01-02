# Ledgerline operations dashboard

From the repository root, run `make up` and open
[http://localhost:5173](http://localhost:5173). Sign in as `operator` with
`DASHBOARD_OPERATOR_PASSWORD` from `infra/compose/.env`, or as `viewer` with
`DASHBOARD_VIEWER_PASSWORD` to look without being able to change anything
([ADR-0045](../../docs/adr/0045-a-dashboard-role-that-only-looks.md)). Use `localhost`
for the browser URL because that's the registered Keycloak callback origin.

Create a tenant with two test wallets, a completed top-up, and an open
reconciliation break:

```sh
infra/compose/dashboard-demo.sh
```

Paste the returned `tenant` UUID into the console. Open the payment to
follow its saga and ledger entries. Use the `payer` and `payee` IDs in the
idempotency tester. The seed script parks a difference in suspense. Open
its reconciliation break and use the payer's account as the INR destination.

To turn on the chaos panel for a local simulation, run
`DASHBOARD_CHAOS_ENABLED=true make up`. The control applies to the whole
mock PSP, and the default dashboard setup has it disabled.

In the container nginx serves the built files and passes the public API on, see
[nginx/](nginx) and [ADR-0042](../../docs/adr/0042-dashboard-sessions-and-live-updates.md).

For frontend development, stop the Compose `ops-dashboard` container and
run these commands in this directory. Keep the Compose backend online.

```sh
npm ci
npm run dev
npm run lint
npm test
npm run build
```

When updating the browser API, edit `openapi.yaml` and run `npm run generate`.
The generated TypeScript is committed. The services' tests check their real answers
against that file ([ADR-0046](../../docs/adr/0046-real-answers-checked-against-the-dashboards-contract.md)),
so a change on one side only fails the build. TypeScript is pinned to the latest
5.x release supported by the OpenAPI generator.

For the browser smoke test, start the stack with the chaos panel enabled,
then run `npx playwright install chromium` and `npm run test:e2e` in this
directory. It seeds its own tenant. The test resets the simulator on exit.
