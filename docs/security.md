# Security

What protects what in Ledgerline, where to find it, and what isn't protected. The
decisions behind it are in ADRs [0028](adr/0028-postgres-keeps-tenants-apart.md) to
[0032](adr/0032-rate-limits-in-redis.md),
[0035](adr/0035-signed-webhooks-to-merchants.md) for webhooks, and
[0042](adr/0042-dashboard-sessions-and-live-updates.md),
[0043](adr/0043-operator-telemetry-and-demo-controls.md) and
[0045](adr/0045-a-dashboard-role-that-only-looks.md) for the dashboard.

## The way of a request

A payment from a merchant's application passes these checks, in this order:

| Check | If it fails | Where |
|---|---|---|
| The token is from our Keycloak, for this service, and still valid | `401` | `ApiSecurityConfiguration` |
| The token has the scope for this endpoint. An endpoint without a rule is closed | `403` | `SecurityConfiguration` in each service |
| The tenant comes from the token. Only with `tenants:act` may the caller name one | `403` | `CallerFilter` |
| The body has at most 64 KiB | `413` | `BodyLimitFilter` |
| The tenant hasn't sent too many requests | `429` | `RateLimitInterceptor`, payment-service only |
| Every query sees only rows of this tenant, whatever it says | nothing found | row-level security in Postgres |
| The change is written to the audit log, in the same transaction | the change is undone | `AuditTrail` |

So a mistake in one place isn't enough to leak data. If a controller forgets to
compare tenants, Postgres still does. If a table has no policy, a test fails before
it is merged.

## Who may do what

| Who | Token | Can reach |
|---|---|---|
| A merchant's application | names its tenant; `payments:read`, `payments:write`, `webhooks:read`, `webhooks:write` | payment-service and notification-service, its own payments and webhooks |
| payment-service | `ledger:*`, `tenants:act` | the ledger, for any tenant |
| reconciliation-service | `ledger:*`, `payments:read`, `payments:settle`, `tenants:act`; one token for each service | the ledger and payment-service, for any tenant |
| Operators and our scripts | `reconciliation:*`, `ledger:*`, `payments:read`, `tenants:act` | everything except paying, settling and webhooks |
| An operator at the dashboard | signed in with PKCE, role `dashboard-operator`; `payments:read`, `payments:write`, `ledger:read`, `reconciliation:read`, `reconciliation:resolve`, `ops:monitor`, `ops:chaos`, `tenants:act` | payments, books and breaks of any tenant, and test payments. The chaos switch only where `payment.ops.demo-enabled` is set |
| A viewer at the dashboard | the same scopes, role `dashboard-viewer` | the same, but only `GET`: no payment, no resolution, no chaos switch |
| The PSP | none; its webhooks are signed ([ADR-0022](adr/0022-psp-webhooks-and-chargebacks.md)) | `POST /psp/webhooks` |

In the database each service has three roles
([ADR-0029](adr/0029-three-database-roles-per-service.md)): the owner only runs
migrations, the app role works for one tenant at a time, and the jobs role may look
across tenants but change almost nothing.

The dashboard's client in Keycloak is public, since a page can't keep a secret, and
anybody in the realm may sign in through it. So its tokens count only with one of two
roles, which `CallerFilter` checks in every service: `dashboard-operator`, or
`dashboard-viewer` for looking only. The page's server
passes on `/v1/` of three services and nothing else. The audit log names the person.

## OWASP API Security Top 10 (2023)

| Risk | What we do | Checked by |
|---|---|---|
| **1. Broken object level authorization** | The tenant comes from the token. Row-level security applies to every query. Another tenant's payment is a `404`, like one that doesn't exist | `TenantIsolationIntegrationTest` in each service, `BuggyQueryIntegrationTest` |
| **2. Broken authentication** | Signature, issuer, audience and lifetime of every token. Tokens live for five minutes. Each is for one service, except the dashboard's, which is for three | `ApiSecurityTest`, `IdentityProviderOutageTest` |
| **3. Broken object property level authorization** | Requests and responses are their own types with only the fields meant for the caller, never database rows | review |
| **4. Unrestricted resource consumption** | Rate limit per tenant, limits on body, page and transaction size, time limits on calls to other services, a bulkhead for the PSP | `RedisRateLimiterTest`, `RateLimitIntegrationTest`, `ApiSecurityTest` |
| **5. Broken function level authorization** | A scope for each endpoint; without a rule it is closed | `EndpointSecurityIntegrationTest` calls every endpoint of a service without a token, with one for another service, and without scopes |
| **6. Unrestricted access to sensitive business flows** | A refund can't exceed its payment, holds stop overdrafts, retries have one effect. `RiskCheck` is where fraud rules would go; today it allows everything | tests of Stages 3 and 5 |
| **7. Server side request forgery** | Only webhook endpoints take a URL. Webhooks go to public addresses over HTTPS, checked before every attempt; redirects aren't followed and answers aren't shown. All other addresses come from our configuration | `PublicInternetOnlyTest`, `HttpWebhookSenderTest`, smoke test |
| **8. Security misconfiguration** | A service refuses to start if row-level security doesn't apply to its role. Without a token only `health` and `prometheus` answer. Containers don't run as root. Trivy scans configuration, dependencies and images in CI | `TenantIsolationCheck`, CI |
| **9. Improper inventory management** | All paths start with a version. The README lists every endpoint | review |
| **10. Unsafe consumption of APIs** | What the PSP says is checked: signature and age of webhooks, amount and currency of every answer. Contradictions open an incident instead of changing a payment | tests of Stages 5 and 6 |

## Secrets

- The repository has none. `infra/compose/.env.example` has throwaway values for the
  local stack; `.env` is ignored by Git. Trivy looks for secrets in CI.
- Containers get them as files in `/run/secrets`, not as environment variables, which
  `docker inspect` shows. Keycloak is the exception: it reads only variables.
- The secrets of merchants' webhooks are derived from one key and stored nowhere. The API
  shows each one once.
- Tokens, passwords and webhook secrets are never logged. A refused request is
  logged with the application and the user's id.

## What isn't protected

Known, and accepted for now:

- **`tenants:act` is the key to everything.** Whoever has the secret of
  payment-service or of our scripts can act for every tenant.
- **The dashboard's roles aren't tied to tenants.** A viewer can look at every tenant, and an
  operator can also resolve breaks and make test payments for every one.
- **The dashboard's tokens lie in the browser tab's storage**, where any script of the page
  could read them. The page runs only its own scripts, by its content security policy.
- **A stolen token works until it expires**, up to five minutes and one more for clocks
  that disagree. Nothing checks for revoked tokens.
- **SQL injection would get around row-level security**, because injected SQL can set
  another tenant. All queries use bind variables.
- **Floods without a valid token aren't limited.** That is for the load balancer of
  Stage 11.
- **A webhook can start a connection into our network**, if its name changes in the moment
  between our check and the connection. No request is sent, because the TLS handshake
  fails. The network has to stop the rest (Stage 11).
- **Whoever has notification-service's webhook key can sign as us**, for every merchant.
- **Health and metrics are open on the same port** as the API. Metrics contain no
  tenants or amounts, but in production they belong on an internal port.
- **Inside the Compose network nothing is encrypted**, and Redis has no password. All
  services share one password per kind of database role there.
- **mock-psp is open.** It stands for somebody else's system, and it has a control API
  to make it misbehave. It must never run next to real services.
- **A database administrator can switch off the triggers** that protect the ledger and
  the audit log.
- **One person can resolve a break of any size.** A real company would ask a second one.
