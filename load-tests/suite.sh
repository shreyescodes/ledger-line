#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
out=${1:?usage: load-tests/suite.sh OUTPUT_DIRECTORY}
k6=${K6_BIN:-k6}
duration=${BENCH_SECONDS:-15}
mkdir -p "$out"
run() { load-tests/run.py --k6 "$k6" "$@"; }

run --profile steady --rate 10 --seconds 5 --out "$out/warmup-payment" > "$out/warmup-payment.log"
run --profile ledger-distributed --rate 100 --seconds 5 --out "$out/warmup-ledger" > "$out/warmup-ledger.log"

failed=0
for profile in steady duplicates hot-account slow-psp ledger-distributed ledger-hot; do
  printf 'Running %s\n' "$profile"
  run --profile "$profile" --seconds "$duration" --out "$out/$profile" > "$out/$profile.log" || failed=1
done
exit "$failed"
