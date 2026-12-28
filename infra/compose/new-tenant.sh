#!/usr/bin/env bash
# Registers a tenant's application at the local Keycloak and prints its credentials. Its tokens name
# the tenant, and the application can't change that (ADR-0030).
#
#   new-tenant.sh <client id> [tenant id]
set -euo pipefail
cd "$(dirname "$0")"
set -a
# shellcheck disable=SC1091
source .env
set +a

client=${1:?usage: new-tenant.sh <client id> [tenant id]}
tenant=${2:-$(uuidgen | tr '[:upper:]' '[:lower:]')}
secret=$(openssl rand -hex 32)
keycloak=${KEYCLOAK_URL:-http://localhost:8180}
[[ "$client" =~ ^[a-z0-9-]{1,60}$ ]] || {
    echo "a client id has only a-z, 0-9 and -" >&2
    exit 1
}
[[ "$tenant" =~ ^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$ ]] || {
    echo "a tenant id is a UUID" >&2
    exit 1
}

admin=$(curl -fsS "$keycloak/realms/master/protocol/openid-connect/token" -d @- \
    <<< "grant_type=password&client_id=admin-cli&username=$KEYCLOAK_ADMIN_USER&password=$KEYCLOAK_ADMIN_PASSWORD" |
    sed -nE 's/.*"access_token":"([^"]+)".*/\1/p')

curl -fsS "$keycloak/admin/realms/ledgerline/clients" \
    -H "Authorization: Bearer $admin" -H "Content-Type: application/json" -d @- > /dev/null <<JSON
{
  "clientId": "$client",
  "secret": "$secret",
  "publicClient": false,
  "serviceAccountsEnabled": true,
  "standardFlowEnabled": false,
  "directAccessGrantsEnabled": false,
  "fullScopeAllowed": false,
  "defaultClientScopes": ["caller", "payments:read", "payments:write", "webhooks:read", "webhooks:write"],
  "optionalClientScopes": [],
  "protocolMappers": [
    {
      "name": "tenant",
      "protocol": "openid-connect",
      "protocolMapper": "oidc-hardcoded-claim-mapper",
      "config": {
        "claim.name": "tenant_id",
        "claim.value": "$tenant",
        "jsonType.label": "String",
        "access.token.claim": "true",
        "id.token.claim": "false"
      }
    }
  ]
}
JSON

echo "TENANT_ID=$tenant"
echo "CLIENT_ID=$client"
echo "CLIENT_SECRET=$secret"
