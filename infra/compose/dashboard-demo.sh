#!/usr/bin/env bash
# Print the IDs for a fresh demo tenant. Uses only the local service APIs.
set -euo pipefail
cd "$(dirname "$0")"

tenant=$(uuidgen | tr '[:upper:]' '[:lower:]')
client=dashboard-demo-$tenant
credentials=$(./new-tenant.sh "$client" "$tenant")
eval "$credentials"
operator=$(./token.sh operations)
shop=$(CLIENT_SECRET="$CLIENT_SECRET" ./token.sh "$CLIENT_ID")
uuid() { uuidgen | tr '[:upper:]' '[:lower:]'; }
ops() { curl -fsS -H "Authorization: Bearer $operator" -H "X-Tenant-Id: $tenant" "$@"; }
pay() { curl -fsS -H "Authorization: Bearer $shop" "$@"; }

open_account() {
  ops http://localhost:8081/v1/accounts -H 'Content-Type: application/json' \
    -H "Idempotency-Key: $(uuid)" -d "{\"type\":\"CUSTOMER_WALLET\",\"currency\":\"INR\",\"holderRef\":\"$1\"}" |
    jq -er .id
}

payer=$(open_account dashboard-alice)
payee=$(open_account dashboard-bob)
topup=$(pay http://localhost:8082/v1/payments -H 'Content-Type: application/json' \
  -H "Idempotency-Key: $(uuid)" -d "{\"type\":\"TOP_UP\",\"payeeAccountId\":\"$payer\",\"amount\":50000,\"currency\":\"INR\"}" |
  jq -er .id)

wait_for() {
  local expected=$1 actual
  shift
  for ((i=0; i<60; i++)); do
    actual=$("$@" | jq -r .status)
    [[ "$actual" == "$expected" ]] && return
    sleep 1
  done
  printf 'Expected %s, got %s\n' "$expected" "$actual" >&2
  return 1
}

wait_for COMPLETED pay "http://localhost:8082/v1/payments/$topup"
day=$(date -u +%F)
curl -fsS http://localhost:8083/control/settlements -H 'Content-Type: application/json' \
  -d "{\"account\":\"$tenant\",\"date\":\"$day\",\"discrepancies\":[{\"reason\":\"AMOUNT_MISMATCH\",\"paymentId\":\"$topup\"}]}" >/dev/null
wait_for COMPLETED ops -X PUT "http://localhost:8084/v1/reconciliations/$day"

jq -n --arg tenant "$tenant" --arg payer "$payer" --arg payee "$payee" --arg topup "$topup" \
  '{tenant:$tenant,payer:$payer,payee:$payee,topup:$topup}'
