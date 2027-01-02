# ADR-0042: Browser operator login and payment snapshots

- **Status:** Accepted
- **Date:** 2026-12-31
- **Stage:** 9

The console uses a separate public Keycloak client, authorization code with S256
PKCE, and `oidc-client-ts`. The local realm allowlists the callback and logout
URLs. The browser keeps the session and pending authorization state in tab
storage. Every service still validates the access token and applies its scope
rules. Tokens issued to `ops-dashboard` also need the signed role
`dashboard-operator`, or `dashboard-viewer` for reading only
([ADR-0045](0045-a-dashboard-role-that-only-looks.md)). The selected tenant travels in `X-Tenant-Id`
under the existing `tenants:act` scope. The SPA clears cached query data
when the tenant changes or the session ends.

In a container, nginx serves the built files and passes `/api/<service>/v1/`
on to the services, so page and API have one origin and no service has to
allow requests from other sites. Nothing else is passed on, `/actuator` in
particular. A content security policy lets the page run its own scripts only,
and talk to its own origin and Keycloak only, because the tokens lie in tab
storage where any script of the page could read them. The image has no Node:
`vite preview` isn't meant for production, and npm came with 29 known holes.

The checked-in OpenAPI contract covers browser routes through a same-origin
proxy. It generates TypeScript types for the fetch client, while the
individual Spring services continue to own their application APIs. Changing
a service response used by the dashboard also requires updating this contract,
which the services' tests enforce
([ADR-0046](0046-real-answers-checked-against-the-dashboards-contract.md)).

The feed sends the current page of 50 payments every time it changes. A
new connection starts with a current page, so the UI converges after a
disconnect without replaying earlier messages. The detail page reads
persisted saga transitions. A short state between two snapshots may only
appear in that history. Older payments remain available through cursor pages.
The feed always carries the unfiltered list. With a filter by status the page asks
for the filtered list every five seconds instead.

Spring MVC runs each stream on a virtual thread. Every snapshot query enters
the verified tenant scope independently and releases its transaction before
writing to the browser. The server bounds concurrent streams, closes each
stream after a short interval, and checks token lifetime before writing data.
The browser reconnects with a current bearer token. This approach keeps
the feed independent of Kafka and gives each replica the same source of
truth. A stream isn't counted as a request and has no trace: it takes as long
as somebody watches, and one open dashboard would otherwise use up the budget
of the SLO `payment-api-fast` and page somebody. One database read per open feed per refresh is a cost to revisit
before exposing the console to a large operator population.

## References

- [oidc-client-ts documentation](https://authts.github.io/oidc-client-ts/)
- [Keycloak Server Administration Guide](https://www.keycloak.org/docs/latest/server_admin/)
- [Spring MVC asynchronous requests](https://docs.spring.io/spring-framework/reference/7.0/web/webmvc/mvc-ann-async.html)
- [openapi-typescript CLI](https://openapi-ts.dev/cli)
