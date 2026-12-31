#!/usr/bin/env bash
# Checks a running local stack (`make up` first, then `make smoke`):
# databases created, Kafka and Redis answering, every service ready,
# a retried ledger write having one effect,
# a transfer reaching notification-service through Kafka exactly once,
# a payment whose answer the PSP loses being completed and posted exactly once,
# a mistake in the PSP's settlement file being found, parked and resolved,
# Prometheus scraping all services, Grafana wired to Prometheus,
# logs that name the payment, one trace from the request through Kafka, which Grafana finds by the payment,
# alert rules that work, and data in every chart of the dashboards,
# Keycloak's tokens deciding who may do what, for which tenant,
# the audit log saying who asked, and Redis counting each tenant's requests,
# a customer approving a merchant's collect request,
# webhooks that can't be sent into our own network,
# and the dashboard's server passing on the public API and nothing else.
set -euo pipefail
cd "$(dirname "$0")"
command -v jq > /dev/null || {
    echo "the smoke test needs jq" >&2
    exit 1
}
set -a
# shellcheck disable=SC1091
source .env
set +a

compose() { docker compose -f compose.yaml "$@"; }
ok() { echo "ok    $*"; }
fail() {
    echo "FAIL  $*" >&2
    exit 1
}
# retry <seconds> <command...>: some checks need a scrape interval or two.
retry() {
    local deadline=$((SECONDS + $1))
    shift
    until "$@"; do
        ((SECONDS < deadline)) || return 1
        sleep 3
    done
}

databases=$(compose exec -T postgres psql -U postgres -tAc "select string_agg(datname, ',' order by datname) from pg_database")
for db in ledger notification payment reconciliation; do
    [[ ",$databases," == *",$db,"* ]] || fail "database $db missing (have: $databases)"
done
ok "postgres has one database per service: $databases"

compose exec -T kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 --list > /dev/null ||
    fail "kafka broker not answering"
ok "kafka broker answers"

[[ "$(compose exec -T redis redis-cli ping | tr -d '\r')" == "PONG" ]] || fail "redis not answering"
ok "redis answers PONG"

# A plain list, because macOS ships bash 3.2, which has no associative arrays.
for entry in ledger-service:8081 payment-service:8082 mock-psp:8083 reconciliation-service:8084 notification-service:8085; do
    service=${entry%%:*}
    body=$(curl -fsS "http://localhost:${entry##*:}/actuator/health/readiness") ||
        fail "$service readiness endpoint not reachable"
    [[ "$body" == *'"status":"UP"'* ]] || fail "$service not ready: $body"
    ok "$service ready: $body"
done

sql() { compose exec -T postgres psql -U postgres -d "$1" -tAc "$2" | tr -d '\r'; }
new_uuid() { sql postgres "select gen_random_uuid()"; }
tenant=$(new_uuid)
ledger=http://localhost:8081
payments=http://localhost:8082
psp=http://localhost:8083
reconciliation=http://localhost:8084
webhooks=http://localhost:8085
# Our own scripts say for which tenant they work. A tenant's application can't: its token says it.
as_operations() { curl -fsS -H "Authorization: Bearer $(./token.sh operations)" -H "X-Tenant-Id: $tenant" "$@"; }
as_tenant() { curl -fsS -H "Authorization: Bearer $(CLIENT_SECRET=$CLIENT_SECRET ./token.sh "$CLIENT_ID")" "$@"; }
# post <who> <url> <idempotency key> <body>: prints the response's headers and, on the last line, its body.
post() {
    "$1" -i "$2" -H "Idempotency-Key: $3" -H "Content-Type: application/json" -d "$4" | tr -d '\r'
}
open_account() { post as_operations "$ledger/v1/accounts" "$1" "{\"type\": \"$2\", \"currency\": \"INR\"}"; }
id_of() { tail -n 1 <<< "$1" | sed -E 's/^\{"id":"([0-9a-f-]{36})".*/\1/'; }

# The same write sent twice with one Idempotency-Key: same answer, one account.
key=$(new_uuid)
first=$(open_account "$key" CUSTOMER_WALLET) || fail "ledger-service refused to open an account"
retry=$(open_account "$key" CUSTOMER_WALLET) || fail "ledger-service refused the retry"
[[ "$(tail -n 1 <<< "$first")" == "$(tail -n 1 <<< "$retry")" ]] || fail "the retry got a different answer: $retry"
grep -qi '^idempotency-replayed: true$' <<< "$retry" || fail "the retry wasn't recognised as one: $retry"
accounts=$(sql ledger "select count(*) from account where tenant_id = '$tenant'")
[[ "$accounts" == "1" ]] || fail "expected 1 account after a retried request, found $accounts"
ok "ledger-service replays a retried write: 2 requests, $accounts account"

# A top-up and a transfer, all the way through the outbox and Kafka into another service's database.
alice=$(id_of "$first")
bob=$(id_of "$(open_account "$(new_uuid)" CUSTOMER_WALLET)")
clearing=$(id_of "$(open_account "$(new_uuid)" PSP_CLEARING)")
post as_operations "$ledger/v1/transactions" "$(new_uuid)" "{\"type\": \"TOP_UP\", \"entries\": [
    {\"accountId\": \"$clearing\", \"side\": \"DEBIT\", \"amount\": 5000, \"currency\": \"INR\"},
    {\"accountId\": \"$alice\", \"side\": \"CREDIT\", \"amount\": 5000, \"currency\": \"INR\"}]}" > /dev/null ||
    fail "ledger-service refused the top-up"
key=$(new_uuid)
for _ in 1 2; do
    post as_operations "$ledger/v1/transfers" "$key" "{\"fromAccountId\": \"$alice\", \"toAccountId\": \"$bob\", \"amount\": 1200, \"currency\": \"INR\"}" > /dev/null ||
        fail "ledger-service refused the transfer"
done
notifications() {
    sql notification "select string_agg(who || ' ' || kind || ' ' || amount, ', ' order by who, kind)
        from (select case account_id when '$alice' then 'alice' when '$bob' then 'bob' else 'clearing' end as who, kind, amount
              from notification where tenant_id = '$tenant') n"
}
expected="alice MONEY_IN 5000, alice MONEY_OUT 1200, bob MONEY_IN 1200"
notified() { [[ "$(notifications)" == "$expected" ]]; }
retry 60 notified || fail "expected the notifications '$expected', found '$(notifications)'"
ok "events reach notification-service through kafka, once each: $expected"

# A customer tops up and pays a merchant. The PSP executes the payment, but answers with errors only
# and loses its webhook too, so payment-service has to ask what became of it.
# The tenant's application pays with its own token.
new_client() { ./new-tenant.sh "smoke-$(new_uuid)"; }
credentials=$(new_client) || fail "keycloak registered no client"
eval "$credentials"
tenant=$TENANT_ID
psp_behaves() { curl -fsS -X PUT "$psp/control/behaviour" -H "Content-Type: application/json" -d "$1" > /dev/null; }
status_of() { as_tenant "$payments/v1/payments/$1" | sed -E 's/.*"status":"([A-Z_]+)".*/\1/'; }
completed() { [[ "$(status_of "$1")" == "COMPLETED" ]]; }
alice=$(id_of "$(open_account "$(new_uuid)" CUSTOMER_WALLET)")
shop=$(id_of "$(open_account "$(new_uuid)" MERCHANT)")
# Bodies go through a variable: bash 3.2 expands braces inside nested quotes.
body="{\"type\": \"TOP_UP\", \"payeeAccountId\": \"$alice\", \"amount\": 50000, \"currency\": \"INR\"}"
response=$(post as_tenant "$payments/v1/payments" "$(new_uuid)" "$body") || fail "payment-service refused the top-up"
topup=$(id_of "$response")
retry 30 completed "$topup" || fail "the top-up is $(status_of "$topup")"

trap 'psp_behaves "{}"' EXIT
psp_behaves '{"fault": "ERROR_AFTER", "faultTimes": 3, "webhooks": "LOST"}' || fail "mock-psp has no control API"
key=$(new_uuid)
body="{\"type\": \"PAYMENT\", \"payerAccountId\": \"$alice\", \"payeeAccountId\": \"$shop\", \"amount\": 40000, \"currency\": \"INR\"}"
response=$(post as_tenant "$payments/v1/payments" "$key" "$body") || fail "payment-service refused the payment"
payment=$(id_of "$response")
response=$(post as_tenant "$payments/v1/payments" "$key" "$body") || fail "payment-service refused the retry"
again=$(id_of "$response")
[[ "$payment" == "$again" ]] || fail "a retried request made a second payment: $payment and $again"
retry 60 completed "$payment" || fail "the payment is $(status_of "$payment")"
path=$(sql payment "select string_agg(to_state, ' > ' order by seq) from payment_transition where payment_id = '$payment'")
[[ "$path" == *"PSP_UNKNOWN > PSP_CONFIRMED"* ]] || fail "the payment was never in doubt: $path"
ok "payment-service finds out about a lost answer: $path"

# DOMAIN.md E1: the customer pays 400.00 and the merchant gets that minus 2%.
balances=$(sql ledger "select string_agg(a.type || ' ' || b.raw_balance, ', ' order by a.type)
    from account a join account_balance b on b.account_id = a.id where a.tenant_id = '$tenant'")
expected="CUSTOMER_WALLET -10000, FEE_REVENUE -800, MERCHANT -39200, PSP_CLEARING 50000"
[[ "$balances" == "$expected" ]] || fail "expected the balances '$expected', found '$balances'"
ok "the ledger has each payment once (debits minus credits): $balances"

# The log line about that payment says whose it is, and to which trace it belongs.
line=$(compose logs --no-log-prefix payment-service | jq -Rrc "fromjson? | select(.paymentId == \"$payment\" and (.message | contains(\"COMPLETED\")))")
[[ "$(jq -r .tenantId <<< "$line")" == "$tenant" ]] || fail "no log line says that $payment is completed: '$line'"
trace=$(jq -r .traceId <<< "$line")
# The same trace is in the payment's row, in the ledger's events, and in Kafka's header.
[[ "$(sql payment "select split_part(traceparent, '-', 2) from payment where id = '$payment'")" == "$trace" ]] ||
    fail "the payment isn't in trace $trace"
[[ "$(sql ledger "select count(*) > 0 from outbox where split_part(traceparent, '-', 2) = '$trace'")" == "t" ]] ||
    fail "the ledger's events aren't in trace $trace"
in_kafka=$(compose exec -T kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 \
    --topic payment.events --from-beginning --timeout-ms 5000 --formatter-property print.headers=true 2> /dev/null |
    grep "$payment" | grep -c "traceparent:00-$trace-" || true)
[[ "$in_kafka" == "1" ]] || fail "expected the payment's event once in kafka with trace $trace, found $in_kafka"
ok "logs name the payment, and one trace leads from it to the ledger and through kafka: $trace"

# Who may see that payment? status <curl arguments...> prints only the status code.
status() { curl -sS -o /dev/null -w '%{http_code}' "$@"; }
own=$(CLIENT_SECRET=$CLIENT_SECRET ./token.sh "$CLIENT_ID")
credentials=$(new_client) || fail "keycloak registered no second client"
other=$(eval "$credentials" && CLIENT_SECRET=$CLIENT_SECRET ./token.sh "$CLIENT_ID")
url="$payments/v1/payments/$payment"
seen="own token $(status "$url" -H "Authorization: Bearer $own")"
seen+=", no token $(status "$url")"
seen+=", another tenant's $(status "$url" -H "Authorization: Bearer $other")"
seen+=", another tenant's with our id $(status "$url" -H "Authorization: Bearer $other" -H "X-Tenant-Id: $tenant")"
seen+=", own token at the ledger $(status "$ledger/v1/invariants" -H "Authorization: Bearer $own")"
expected="own token 200, no token 401, another tenant's 404, another tenant's with our id 403, own token at the ledger 401"
[[ "$seen" == "$expected" ]] || fail "expected '$expected', found '$seen'"
ok "tokens keep tenants and services apart: $seen"

# The audit log says which application asked for the payments. Retries aren't in it.
audited=$(sql payment "select string_agg(action, ', ' order by id) from audit_log
    where tenant_id = '$tenant' and client = '$CLIENT_ID'")
[[ "$audited" == "POST /v1/payments, POST /v1/payments" ]] || fail "expected both payments in the audit log, found '$audited'"
ok "the audit log has each payment once, asked for by $CLIENT_ID"

# The merchant asks for 25.00 at the customer's address, and the customer approves (ADR-0034).
body="{\"address\": \"alice@acme\", \"accountId\": \"$alice\"}"
as_tenant "$payments/v1/payment-addresses" -H "Content-Type: application/json" -d "$body" > /dev/null ||
    fail "payment-service registered no payment address"
body="{\"payeeAccountId\": \"$shop\", \"payerAddress\": \"alice@acme\", \"amount\": 2500, \"currency\": \"INR\"}"
response=$(post as_tenant "$payments/v1/collect-requests" "$(new_uuid)" "$body") || fail "payment-service refused the collect request"
collect=$(id_of "$response")
response=$(post as_tenant "$payments/v1/collect-requests/$collect/approve" "$(new_uuid)" "") || fail "the approval was refused"
collected=$(id_of "$response")
retry 60 completed "$collected" || fail "the collected payment is $(status_of "$collected")"
outcome=$(sql payment "select state || ', payment ' || (payment_id = '$collected') from collect_request where id = '$collect'")
[[ "$outcome" == "APPROVED, payment true" ]] || fail "the collect request is '$outcome'"
ok "a customer approves a collect request, which pays it"

# Merchants choose where webhooks go, but not into our own network (ADR-0035).
endpoints="$webhooks/v1/webhook-endpoints"
refused=""
for target in http://ledger-service:8080/v1/accounts https://ledger-service/ https://169.254.169.254/ https://localhost/; do
    body="{\"accountId\": \"$shop\", \"url\": \"$target\"}"
    refused+="$(status "$endpoints" -H "Authorization: Bearer $own" -H "Content-Type: application/json" -d "$body") "
done
[[ "$refused" == "422 422 422 422 " ]] || fail "expected four times 422 for webhooks into our own network, found '$refused'"
[[ "$(status "$endpoints?accountId=$shop")" == "401" ]] || fail "webhook endpoints can be seen without a token"
[[ "$(sql notification "select count(*) from webhook_endpoint where tenant_id = '$tenant'")" == "0" ]] ||
    fail "a refused webhook endpoint was saved"
ok "webhooks can't be sent into our own network"

dashboard=http://localhost:5173
curl -fsSI "$dashboard/payments/any" | grep -qi "^content-security-policy: default-src 'none'" ||
    fail "the dashboard has no content security policy"
seen=""
for path in payment/v1/payments/recent ledger/v1/invariants reconciliation/v1/breaks payment/actuator/prometheus \
    payment/v1/../actuator/prometheus payment/v1/%2e%2e/actuator/prometheus ledger/v2/any; do
    seen+=" $(curl -sS --path-as-is -o /dev/null -w '%{http_code}' "$dashboard/api/$path")"
done
[[ "$seen" == " 401 401 401 404 404 404 404" ]] || fail "the dashboard's server passes on the wrong requests:$seen"
ok "the dashboard's server passes on the public API and nothing else:$seen"

# 300 requests at once are more than the limit of 100 and 50 a second (ADR-0032).
answers=$(curl -sS --parallel --parallel-max 50 -o /dev/null -w '%{http_code}\n' \
    -H "Authorization: Bearer $own" "$url?n=[1-300]" | sort | uniq -c | awk '{printf "%s%s x %s", sep, $1, $2; sep = ", "}')
[[ "$answers" =~ ^[0-9]+\ x\ 200,\ [0-9]+\ x\ 429$ ]] || fail "expected some 200 and some 429, found '$answers'"
bucket=$(compose exec -T redis redis-cli --scan --pattern "payment:rate:*:$tenant")
[[ -n "$bucket" ]] || fail "the requests weren't counted in redis"
ok "a tenant that sends 300 requests at once is slowed down: $answers"

# The PSP settles the top-up with 1.00 too much. Its file is for today, which only this stack allows.
psp_behaves "{}"
today=$(sql postgres "select (now() at time zone 'utc')::date")
body="{\"account\": \"$tenant\", \"date\": \"$today\", \"discrepancies\": [{\"reason\": \"AMOUNT_MISMATCH\", \"paymentId\": \"$topup\"}]}"
curl -fsS "$psp/control/settlements" -H "Content-Type: application/json" -d "$body" > /dev/null ||
    fail "mock-psp made no settlement file"
day_done() {
    as_operations -X PUT "$reconciliation/v1/reconciliations/$today" | grep -q '"status":"COMPLETED"'
}
retry 60 day_done || fail "$today isn't reconciled: $(as_operations "$reconciliation/v1/reconciliations/$today")"
breaks=$(sql reconciliation "select string_agg(reason || ' ' || state, ', ') from settlement_break where tenant_id = '$tenant'")
[[ "$breaks" == "AMOUNT_MISMATCH OPEN" ]] || fail "expected one AMOUNT_MISMATCH, found '$breaks'"
own_accounts() {
    sql ledger "select string_agg(a.type || ' ' || b.raw_balance, ', ' order by a.type)
        from account a join account_balance b on b.account_id = a.id
        where a.tenant_id = '$tenant' and a.type in ('PSP_CLEARING', 'SETTLEMENT_BANK', 'SUSPENSE')"
}
expected="PSP_CLEARING 0, SETTLEMENT_BANK 50100, SUSPENSE -100"
[[ "$(own_accounts)" == "$expected" ]] || fail "expected '$expected', found '$(own_accounts)'"
break=$(sql reconciliation "select id from settlement_break where tenant_id = '$tenant'")
body="{\"action\": \"MOVE\", \"destinations\": [{\"currency\": \"INR\", \"accountId\": \"$alice\"}], \"note\": \"smoke test\"}"
as_operations -X PUT "$reconciliation/v1/breaks/$break/resolution" -H "Content-Type: application/json" -d "$body" |
    grep -q '"status":"RESOLVED"' || fail "break $break isn't resolved"
expected="PSP_CLEARING 0, SETTLEMENT_BANK 50100, SUSPENSE 0"
[[ "$(own_accounts)" == "$expected" ]] || fail "expected '$expected', found '$(own_accounts)'"
ok "reconciliation-service finds a wrong amount, parks it and resolves it: $expected"

all_services_scraped() {
    curl -fsS -G "http://localhost:9090/api/v1/query" \
        --data-urlencode 'query=sum(up{job="ledgerline-services"})' | grep -q '"5"\]'
}
retry 90 all_services_scraped || fail "prometheus is not scraping all 5 services"
ok "prometheus scrapes all 5 services"

from_grafana() {
    curl -fsS -u "$GRAFANA_ADMIN_USER:$GRAFANA_ADMIN_PASSWORD" "http://localhost:${GRAFANA_HOST_PORT:-3000}/api/datasources/$1" "${@:2}"
}
for source in prometheus tempo; do
    from_grafana "uid/$source/health" | grep -q '"status":"OK"' || fail "grafana can't reach its data source $source"
done
ok "grafana reaches prometheus and tempo"

# The trace that is in the log and in kafka can be found by the payment's id, and all three services sent their
# part. They send every few seconds, and tempo needs some more until it finds something.
found=""
traced() {
    found=$(from_grafana proxy/uid/tempo/api/search -G --data-urlencode "q={span.paymentId=\"$payment\"}" |
        jq -r '[.traces[]?.traceID] | join(",")') || return 1
    # Tempo leaves out zeros at the beginning.
    [[ -n "$found" && "$trace" =~ ^0*"$found"$ ]] || return 1
    found=$(from_grafana "proxy/uid/tempo/api/traces/$trace" -H "Accept: application/json" | jq -r '[.batches[].resource.attributes[] |
        select(.key == "service.name").value.stringValue] | unique | join(", ")')
    [[ "$found" == "ledger-service, notification-service, payment-service" ]]
}
retry 60 traced || fail "expected trace $trace with three services for payment $payment, found '$found'"
ok "tempo finds the payment's trace, with the steps of $found"

rules=$(curl -fsS http://localhost:9090/api/v1/rules | jq -r '[.data.groups[].rules[]] |
    "\(map(select(.type == "alerting")) | length) alerts, \(map(select(.health != "ok" and .health != "unknown")) | length) broken rules"')
[[ "$rules" == "$(cat prometheus/rules/*.yml | grep -c -- '- alert:') alerts, 0 broken rules" ]] || fail "prometheus has $rules"
ok "prometheus knows our rules: $rules"

# Every chart has data. It takes some traffic for a while, because a rate needs two scrapes. These
# two are empty when all is well.
fine_if_empty="Alerts that are firing|Endpoints that failed"
charts=$(jq -r --arg skip "$fine_if_empty" '.title as $board | .panels[] | select(.targets) |
    select(.title | test($skip) | not) | .title as $chart | .targets[] | select(.expr) | [$board, $chart, .expr] | join("\t")' grafana/dashboards/*.json)
total=$(wc -l <<< "$charts" | tr -d ' ')
charts_have_data() {
    local board chart query answer missing=""
    post as_tenant "$payments/v1/payments" "$(new_uuid)" "$body" > /dev/null || true
    while IFS=$'\t' read -r board chart query; do
        query=${query//\$__rate_interval/5m}
        query=${query//\$__range/1h}
        query=${query//\$application/payment-service}
        answer=$(curl -sS -G http://localhost:9090/api/v1/query --data-urlencode "query=$query")
        # NaN is what a share of nothing gives, so it isn't data.
        jq -e '[.data.result[]? | select(.value[1] != "NaN")] | length > 0' <<< "$answer" > /dev/null ||
            missing+="$board"$'\t'"$chart"$'\t'"$query"$'\n'
    done <<< "$charts"
    charts=${missing%$'\n'}
    [[ -z "$charts" ]]
}
body="{\"type\": \"PAYMENT\", \"payerAccountId\": \"$alice\", \"payeeAccountId\": \"$shop\", \"amount\": 100, \"currency\": \"INR\"}"
retry 120 charts_have_data || fail "charts without data:"$'\n'"$charts"
ok "every chart has data: $total queries"

echo "SMOKE TEST PASSED"
