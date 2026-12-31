#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
action=${1:?usage: load-tests/stack.sh up|down|ps}
case "$action" in
  up)
    make env
    set -- up -d --no-build --wait --wait-timeout 300 postgres database-roles kafka redis keycloak ledger-service payment-service mock-psp
    ;;
  down|ps) set -- "$action" ;;
  *) echo "usage: load-tests/stack.sh up|down|ps" >&2; exit 2 ;;
esac
exec docker compose -p ledgerline-perf -f infra/compose/compose.yaml -f load-tests/compose.yaml "$@"
