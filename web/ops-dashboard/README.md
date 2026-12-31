# Operations dashboard — work in progress

Stage 9 has started. This directory currently contains tested presentation
components for payment history, account balances and invariant reports; it is not a runnable
application yet. Authentication, service integration, the live feed, remaining
operational screens and the end-to-end demo are still to be built.

With Node.js installed, run:

```sh
npm ci
npm test
npm run typecheck
```

Amounts returned by the APIs are integer minor units. The balance component
refuses to display a value outside JavaScript's safe integer range as an exact
number. The eventual API client must preserve large integers without rounding.
