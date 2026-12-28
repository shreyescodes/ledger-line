#!/usr/bin/env bash
# Sends steady traffic to the running local stack, so that the dashboards have something to show:
#
#   traffic.sh [seconds] [rounds per second]        5 minutes and 1 round, if you don't say
#
# A round is a top-up, a payment to a merchant, a transfer between customers, and a look at a
# payment. Ends with a count of the answers. "000" means that there was none. Don't run it together
# with the smoke test, which orders faults from the PSP for one certain payment.
set -euo pipefail
cd "$(dirname "$0")"
seconds=${1:-300}
rounds=${2:-1}
payments=http://localhost:8082
ledger=http://localhost:8081

eval "$(./new-tenant.sh "traffic-$(date +%s)")"
operations=$(./token.sh operations)
own_token() { CLIENT_SECRET=$CLIENT_SECRET ./token.sh "$CLIENT_ID"; }
account() {
    curl -fsS "$ledger/v1/accounts" -H "Authorization: Bearer $operations" -H "X-Tenant-Id: $TENANT_ID" \
        -H "Idempotency-Key: $TENANT_ID-$1" -H "Content-Type: application/json" \
        -d "{\"type\": \"$2\", \"currency\": \"INR\"}" | sed -E 's/^\{"id":"([0-9a-f-]{36})".*/\1/'
}
alice=$(account alice CUSTOMER_WALLET)
bob=$(account bob CUSTOMER_WALLET)
shop=$(account shop MERCHANT)

answers=$(mktemp -d)
trap 'wait; sort "$answers"/* | uniq -c | sort -rn' EXIT
trap 'exit 0' INT TERM

# One curl for all requests of a round, each with its own key.
pay() {
    cat << EOF
url = "$payments/v1/payments"
header = "Authorization: Bearer $token"
header = "Content-Type: application/json"
header = "Idempotency-Key: $TENANT_ID-$1"
data = "{\"type\": \"$2\", $3, \"currency\": \"INR\"}"
output = "/dev/null"
write-out = "$2 %{http_code}\n"
max-time = 10
next
EOF
}
round() {
    {
        pay "$1-top-up" TOP_UP "\\\"payeeAccountId\\\": \\\"$alice\\\", \\\"amount\\\": 5000"
        pay "$1-payment" PAYMENT "\\\"payerAccountId\\\": \\\"$alice\\\", \\\"payeeAccountId\\\": \\\"$shop\\\", \\\"amount\\\": 2000"
        pay "$1-p2p" P2P "\\\"payerAccountId\\\": \\\"$alice\\\", \\\"payeeAccountId\\\": \\\"$bob\\\", \\\"amount\\\": 1000"
        cat << EOF
url = "$payments/v1/payments/$2"
header = "Authorization: Bearer $token"
output = "/dev/null"
write-out = "GET %{http_code}\n"
max-time = 10
EOF
    } | curl -sS --parallel -K - 2> /dev/null > "$answers/$1" || true
}

token=$(own_token)
first=$(curl -fsS "$payments/v1/payments" -H "Authorization: Bearer $token" -H "Content-Type: application/json" \
    -H "Idempotency-Key: $TENANT_ID-first" \
    -d "{\"type\": \"TOP_UP\", \"payeeAccountId\": \"$alice\", \"amount\": 100000, \"currency\": \"INR\"}" |
    sed -E 's/^\{"id":"([0-9a-f-]{36})".*/\1/')
echo "tenant $TENANT_ID sends $((4 * rounds)) requests a second for $seconds seconds"
SECONDS=0
while ((SECONDS < seconds)); do
    # Tokens are valid for five minutes. During an outage of Keycloak, go on with the old one.
    if ((SECONDS / 120 > ${renewed:-0})); then
        renewed=$((SECONDS / 120))
        token=$(own_token 2> /dev/null) || true
    fi
    for ((n = 0; n < rounds; n++)); do
        round "$SECONDS-$n" "$first" &
    done
    sleep 1
done
