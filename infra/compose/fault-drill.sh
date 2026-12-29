#!/usr/bin/env bash
# Breaks something in the running local stack and doesn't say what. Find it with the dashboards.
#
#   traffic.sh 900 &            faults only show when somebody uses the system
#   fault-drill.sh start        break something, chosen at random. Give it two or three minutes
#   fault-drill.sh end          say what it was, and repair it
#   fault-drill.sh list         what it can be (a spoiler). "start <name>" chooses one
#
# It doesn't repeat a fault until all have had their turn.
set -euo pipefail
cd "$(dirname "$0")"
now=${TMPDIR:-/tmp}/ledgerline-fault
past=$now-past

# name | what it is
faults="psp-fails|The PSP answers every payment with an error, before it executes it
psp-slow|The PSP needs 2.5 s for every payment
psp-silent|The PSP executes payments but never answers, neither to payments nor to status checks, and its webhooks get lost
ledger-down|ledger-service is stopped
ledger-hangs|ledger-service is frozen: it accepts connections and never answers
kafka-down|Kafka is stopped
redis-down|Redis is stopped
postgres-hangs|Postgres is frozen, for all services
notifications-down|notification-service is stopped
inbox-locked|A forgotten transaction locks the table inbox of notification-service
payments-locked|A forgotten transaction locks the table payment of payment-service
wrong-balance|Somebody changed the balance of an account by hand
poison-event|A message in payment.events isn't an event
nothing|Nothing is broken"

compose() { docker compose -f compose.yaml "$@" > /dev/null 2>&1; }
psp_behaves() { curl -fsS -X PUT localhost:8083/control/behaviour -H 'Content-Type: application/json' -d "$1" > /dev/null; }
sql() { docker compose -f compose.yaml exec -T postgres psql -U postgres -d "$1" -tAc "$2"; }
# Locks a table until the session is ended.
lock() {
    compose exec -d -e PGAPPNAME=fault-drill postgres \
        psql -U postgres -d "$1" -c "BEGIN; LOCK TABLE $2 IN ACCESS EXCLUSIVE MODE; SELECT pg_sleep(7200)"
}
unlock() { sql postgres "SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE application_name = 'fault-drill'" > /dev/null; }
# The oldest account that may go below zero, so that no constraint gets in the way.
change_balance() {
    sql ledger "UPDATE account_balance SET raw_balance = raw_balance + $1 WHERE account_id =
        (SELECT account_id FROM account_balance WHERE NOT non_negative ORDER BY account_id LIMIT 1)" > /dev/null
}

break_it() {
    case $1 in
        psp-fails) psp_behaves '{"fault": "ERROR_BEFORE"}' ;;
        psp-slow) psp_behaves '{"latencyMillis": 2500}' ;;
        psp-silent) psp_behaves '{"fault": "TIMEOUT_AFTER", "statusFault": "TIMEOUT_AFTER", "webhooks": "LOST"}' ;;
        ledger-down) compose stop ledger-service ;;
        ledger-hangs) compose pause ledger-service ;;
        kafka-down) compose stop kafka ;;
        redis-down) compose stop redis ;;
        postgres-hangs) compose pause postgres ;;
        notifications-down) compose stop notification-service ;;
        inbox-locked) lock notification inbox ;;
        payments-locked) lock payment payment ;;
        wrong-balance) change_balance 100 ;;
        poison-event)
            echo "somebody|this isn't an event" | docker compose -f compose.yaml exec -T kafka \
                /opt/kafka/bin/kafka-console-producer.sh --bootstrap-server localhost:9092 --topic payment.events \
                --reader-property parse.key=true --reader-property 'key.separator=|' > /dev/null 2>&1
            ;;
        nothing) ;;
    esac
}
repair() {
    case $1 in
        psp-*) psp_behaves '{}' ;;
        ledger-down) compose start ledger-service ;;
        ledger-hangs) compose unpause ledger-service ;;
        kafka-down) compose start kafka ;;
        redis-down) compose start redis ;;
        postgres-hangs) compose unpause postgres ;;
        notifications-down) compose start notification-service ;;
        *-locked) unlock ;;
        wrong-balance) change_balance -100 ;;
        poison-event | nothing) ;;
    esac
}

case ${1:-} in
    start)
        [[ ! -f $now ]] || { echo "something is broken already: fault-drill.sh end" >&2; exit 1; }
        fault=${2:-}
        if [[ -z $fault ]]; then
            touch "$past"
            left=$(cut -d'|' -f1 <<< "$faults" | grep -vxFf "$past" || true)
            [[ -n $left ]] || { : > "$past"; left=$(cut -d'|' -f1 <<< "$faults"); }
            fault=$(sed -n "$((RANDOM % $(wc -l <<< "$left") + 1))p" <<< "$left")
        fi
        grep -q "^$fault|" <<< "$faults" || { echo "no such fault: $fault" >&2; exit 1; }
        break_it "$fault" || { echo "that didn't work: is the stack running?" >&2; exit 1; }
        # Encoded, so that nobody reads it by accident.
        date -u "+$fault %H:%M:%S" | base64 > "$now"
        echo "$fault" >> "$past"
        echo "Something may be broken now. What is it?"
        ;;
    end)
        [[ -f $now ]] || { echo "nothing was broken by this script" >&2; exit 1; }
        read -r fault since < <(base64 -d < "$now")
        repair "$fault"
        mv "$now" "$now-last"
        echo "since $since UTC: $fault. $(sed -n "s/^$fault|//p" <<< "$faults"). Repaired at $(date -u +%H:%M:%S) UTC."
        ;;
    list) column -t -s'|' <<< "$faults" ;;
    *) sed -n '2,10p' "$0" | sed 's/^# \{0,1\}//' ;;
esac
