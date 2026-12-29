#!/usr/bin/env bash
# Checks the alerts without a running stack: the rules are valid, their tests pass, every alert has a
# test and a runbook, and the charts that the runbooks name exist. Needs jq, and promtool or Docker for
# the Prometheus image of the local stack.
set -euo pipefail
cd "$(dirname "$0")/.."
rules=infra/compose/prometheus/rules
tests=infra/compose/prometheus/tests
runbooks=docs/runbooks

fail() {
    echo "FAIL  $*" >&2
    exit 1
}
run_promtool() {
    if command -v promtool > /dev/null; then
        promtool "$@"
    else
        docker run --rm -v "$PWD:/work:ro" -w /work --entrypoint promtool \
            "$(sed -n 's/^ *image: *\(prom\/prometheus:.*\)$/\1/p' infra/compose/compose.yaml)" "$@"
    fi
}

alerts=$(sed -n 's/^ *- alert: *//p' $rules/*.yml)
for alert in $alerts; do
    grep -q "alertname=\"$alert\", alertstate=\"firing\"" $tests/*.yml || fail "no test in which $alert fires"
done

# An alert names its runbook. The ones on SLOs have a runbook for each SLO.
wanted=$(sed -n 's/.*runbook: *\([a-z-]*\)}.*/\1/p' $rules/*.yml
    sed -n 's/^ *labels: {slo: *\([a-z-]*\)}.*/slo-\1/p' $rules/*.yml)
wanted=$(sort -u <<< "$wanted")
for runbook in $wanted; do
    [[ -f $runbooks/$runbook.md ]] || fail "$runbooks/$runbook.md is missing"
done
for file in "$runbooks"/*.md; do
    name=$(basename "$file" .md)
    [[ $name == README ]] || grep -qx -- "$name" <<< "$wanted" || fail "no alert leads to $file"
done
# Charts are in *italics*, dashboards in **bold**. The beginning of a chart's name is enough.
charts=$(jq -r '.panels[].title' infra/compose/grafana/dashboards/*.json)
for file in "$runbooks"/*.md; do
    [[ $file == */README.md ]] && continue
    while read -r chart; do
        awk -v name="$chart" 'index($0, name) == 1 { found = 1 } END { exit !found }' <<< "$charts" ||
            fail "$file: there is no chart \"$chart\""
    done < <(sed 's/\*\*[^*]*\*\*//g' "$file" | grep -oE '\*[^* ][^*]*\*' | tr -d '*')
done

echo "ok    $(wc -l <<< "$alerts" | tr -d ' ') alerts, each with a test, and $(wc -l <<< "$wanted" | tr -d ' ') runbooks"

run_promtool check rules $rules/*.yml
run_promtool test rules $tests/*.yml
