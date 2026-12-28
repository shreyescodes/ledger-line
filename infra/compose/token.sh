#!/usr/bin/env bash
# Prints an access token of the local Keycloak. It is valid for five minutes.
#
#   token.sh operations                             for our own scripts; may act for any tenant
#   CLIENT_SECRET=... token.sh <client id>          for a tenant's client, see new-tenant.sh
#
# A second argument names the scopes to ask for.
set -euo pipefail

client=${1:?usage: token.sh <client id> [scopes]}
scopes=${2:-}
if [[ "$client" == "operations" ]]; then
    env_file="$(dirname "$0")/.env"
    CLIENT_SECRET=${CLIENT_SECRET:-$(sed -n 's/^OPERATIONS_CLIENT_SECRET=//p' "$env_file")}
    scopes=${scopes:-ledger:read ledger:write payments:read reconciliation:read reconciliation:run reconciliation:resolve tenants:act}
fi
: "${CLIENT_SECRET:?set CLIENT_SECRET to the secret of $client}"

request="grant_type=client_credentials&client_id=$client&client_secret=$CLIENT_SECRET"
[[ -z "$scopes" ]] || request+="&scope=${scopes// /%20}"
# The secret goes through stdin, so it doesn't show up in the list of processes.
answer=$(curl -sS "${KEYCLOAK_URL:-http://localhost:8180}/realms/ledgerline/protocol/openid-connect/token" -d @- \
    <<< "$request")
token=$(sed -nE 's/.*"access_token":"([^"]+)".*/\1/p' <<< "$answer")
[[ -n "$token" ]] || {
    echo "no token for $client: $answer" >&2
    exit 1
}
echo "$token"
