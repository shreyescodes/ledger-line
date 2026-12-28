# ADR-0030: Access tokens say who calls, what they may do, and for which tenant

- **Status:** Accepted
- **Date:** 2026-12-28
- **Stage:** 7

## Context

So far callers named their tenant and themselves in the headers `X-Tenant-Id` and
`X-Operator`, and were believed. Keeping tenants apart in the database
([ADR-0028](0028-postgres-keeps-tenants-apart.md)) is worth nothing if anyone can
say who they are. The brief names Keycloak and OAuth2.

## Decision

1. **Every endpoint needs a JWT from Keycloak**, sent as a bearer token. The
   services check its signature, issuer, lifetime and audience. Exceptions: health
   and metrics, and the PSP's webhooks, which are signed
   ([ADR-0022](0022-psp-webhooks-and-chargebacks.md)).
2. **A tenant's token carries its id in the claim `tenant_id`.** Keycloak puts it
   there, and the tenant's application can't change it.
3. **Only the scope `tenants:act` allows naming a tenant in `X-Tenant-Id`.** Our
   own services and operators have it. A token that names a tenant is good for
   that tenant only, even with this scope.
4. **Scopes say what a token may do**, such as `ledger:write` or
   `payments:settle`. Each service lists its rules in one place, and a request
   that no rule covers is refused. So a new endpoint is closed until somebody
   decides who may use it.
5. **A token is for one audience.** The scope decides it: `ledger:*` is good for
   ledger-service only. payment-service gets one token for the ledger;
   reconciliation-service gets one for each of the two services it calls. A
   service that received a token can't use it elsewhere.
6. **Services get their own tokens** with client credentials, and keep them until
   shortly before they expire. They don't pass on the caller's.
7. **The signing keys are cached for five minutes, and used for up to an hour
   while Keycloak can't be reached.** An unknown key makes a service fetch the
   keys again, but at most twice in 30 seconds. Otherwise anyone could make us
   flood Keycloak with forged tokens.
8. **If a token can't be checked the answer is 503, not 401.** A client would
   throw away a good token after a 401.
9. **To another service, 401, 403 and 429 mean "not now".** They are about our
   access and not about the payment. A wrong setting must delay payments, not
   fail them.

## Alternatives considered

- **API keys** in our own database. Simple for clients. We would have to store,
  rotate and check them ourselves, for every service.
- **Opaque tokens**, which Keycloak checks for each request. They can be revoked
  at once, but then every request depends on Keycloak.
- **Forward the caller's token to the ledger.** The ledger would know the
  merchant. But a merchant's token would then work at the ledger directly, and
  the saga goes on for minutes after the token has expired.
- **Mutual TLS between services.** It proves which service calls, not for whom or
  what it may do. It would be a good addition in production.

## Consequences

- **A stolen token works until it expires**, up to five minutes, plus a minute for
  clocks that disagree. Nothing checks for revoked tokens.
- **`tenants:act` is the key to everything.** Whoever steals payment-service's
  secret can act for every tenant at the ledger.
- The ledger sees payment-service as the caller, not the merchant. Who asked for a
  payment is in payment-service's audit log.
- Tests use a small issuer of their own (`TokenIssuer`), so they don't start
  Keycloak. The smoke test uses the real one with the real realm.
- `EndpointSecurityContractTest` calls every endpoint a service has: without a
  token, with one for another service, and without scopes.
