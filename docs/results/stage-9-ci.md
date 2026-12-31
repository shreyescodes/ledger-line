# Stage 9 acceptance run: CI on `main`

The same demo as in the [local run](stage-9-local-run.md), on GitHub's machines and on the merged
code. Excerpts are copied from the run's logs, trimmed but not edited. This is a correctness run,
not a performance measurement.

## Run

- Run: https://github.com/shreyescodes/ledger-line/actions/runs/53006297810
- Commit: `bc38fa138c36aca975a7684f609b3121b817d92f` (`main`, tagged `v0.9`)
- Started: 2026-12-31T17:13:26Z, finished: 2026-12-31T17:26:10Z (UTC)
- Result: **success**. 107 test classes, 1082 tests, 0 skipped, 0 failures, 0 errors

| Job | Result |
|---|---|
| Build and test | success |
| Dependency, secret and config scan | success |
| Local stack smoke test | success |
| Operations dashboard | success |
| Image scan (all five services and the dashboard) | success |
| Posting strategy benchmark | skipped |

## The dashboard

Component tests, then the browser demo against the whole stack: from sign-in to a resolved
settlement break.

```text
Test Files  1 passed (1)
     Tests  6 passed (6)
1 passed (10.7s)
```

## Smoke test of the local stack

The lines about this stage. The numbers are HTTP statuses: the public API asks for a token, and
everything else isn't there.

```text
ok    the dashboard's server passes on the public API and nothing else: 401 401 401 404 404 404 404
SMOKE TEST PASSED
```
