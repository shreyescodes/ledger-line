#!/usr/bin/env bash
# The benchmark's own stack, beside the normal one: other ports, another database volume.
#
#   up      start everything the load tests need, with images that exist already
#   ledger  start only ledger-service afresh, with the LEDGERLINE_PERF_... settings of the caller
#   ps, down
#   clean   down, and delete the benchmark's database
set -euo pipefail
cd "$(dirname "$0")/.."
compose=(docker compose -p ledgerline-perf -f infra/compose/compose.yaml -f load-tests/compose.yaml)
start=(up -d --no-build --wait --wait-timeout 300)
case "${1:-}" in
  up)
    make env
    "${compose[@]}" "${start[@]}" postgres database-roles kafka redis keycloak ledger-service payment-service mock-psp
    ;;
  ledger) "${compose[@]}" "${start[@]}" --no-deps --force-recreate ledger-service ;;
  down|ps) "${compose[@]}" "$1" ;;
  clean) "${compose[@]}" down --volumes ;;
  *) echo "usage: load-tests/stack.sh up|ledger|ps|down|clean" >&2; exit 2 ;;
esac
