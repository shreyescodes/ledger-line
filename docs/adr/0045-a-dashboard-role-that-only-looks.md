# ADR-0045: A dashboard role that may only look

- **Status:** Accepted
- **Date:** 2026-12-31
- **Stage:** 9 (follow-up)

## Context

Until now, whoever could open the dashboard could also resolve breaks and make test
payments, for every tenant. Support staff and developers mostly need to look.

A token from the dashboard's client carries all the scopes the page asks for, whoever
signs in. So something has to decide by person.

## Decision

A second role in the realm, `dashboard-viewer`. For tokens issued to `ops-dashboard`,
`CallerFilter`, which every service shares, checks:

| Role in the token    | May                                 |
| -------------------- | ----------------------------------- |
| `dashboard-operator` | everything the token's scopes allow |
| `dashboard-viewer`   | `GET` and `HEAD` only               |
| neither              | nothing: 403                        |

With both roles, the operator's counts. The scopes are checked as before, in addition.

This works because reading and writing follow the HTTP methods in all our services: no `GET`
changes anything. An endpoint added later is closed to viewers unless it is a `GET`, so
forgetting about the role is safe.

The page hides what a viewer can't use and says why. That is a courtesy, not the
protection: the browser test takes a viewer's token and gets a 403 from the service itself.

A viewer can still look at every tenant. The role limits what somebody can change, not
whom they can see.

## Alternatives

- **Give viewers fewer scopes in Keycloak**, by tying each scope to a role. The scopes are
  shared with our services' own clients, so the tie would affect those too. A second
  client for viewers would avoid that, at the price of a second login configuration in
  the page.
- **Check a role at each endpoint.** Precise, but every new endpoint would have to remember it.
