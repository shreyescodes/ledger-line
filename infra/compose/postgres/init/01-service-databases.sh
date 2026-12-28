#!/usr/bin/env bash
# One database per service, never shared (ADR-0009), and three roles for each (ADR-0029):
#
#   <service>_service  owns the tables and runs the migrations, nothing else
#   <service>_app      serves requests and events; row-level security limits it to one tenant
#   <service>_jobs     finds work and cleans up across tenants; may change next to nothing
#
# The migrations grant the last two what they need. Safe to run again: it creates what is missing
# and sets the passwords, so an existing database gets new roles and a changed password takes effect.
set -euo pipefail

# Like the official Postgres image: NAME_FILE names a file that holds the value of NAME.
for name in PGPASSWORD SERVICE_DB_PASSWORD APP_DB_PASSWORD JOBS_DB_PASSWORD; do
    file="${name}_FILE"
    [[ -z "${!file:-}" ]] || export "$name=$(< "${!file}")"
done

: "${SERVICE_DB_PASSWORD:?SERVICE_DB_PASSWORD must be set}"
: "${APP_DB_PASSWORD:?APP_DB_PASSWORD must be set}"
: "${JOBS_DB_PASSWORD:?JOBS_DB_PASSWORD must be set}"

for service in ledger payment reconciliation notification; do
    psql --quiet --set ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname postgres \
        --set db="$service" --set owner="${service}_service" --set app="${service}_app" --set jobs="${service}_jobs" \
        --set owner_password="$SERVICE_DB_PASSWORD" --set app_password="$APP_DB_PASSWORD" \
        --set jobs_password="$JOBS_DB_PASSWORD" <<'SQL'
SELECT format('CREATE ROLE %I LOGIN', role)
FROM unnest(ARRAY[:'owner', :'app', :'jobs']) AS role
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = role) \gexec
ALTER ROLE :"owner" PASSWORD :'owner_password';
ALTER ROLE :"app" PASSWORD :'app_password';
ALTER ROLE :"jobs" PASSWORD :'jobs_password';

SELECT format('CREATE DATABASE %I OWNER %I', :'db', :'owner')
WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = :'db') \gexec
REVOKE ALL ON DATABASE :"db" FROM PUBLIC;
GRANT CONNECT ON DATABASE :"db" TO :"app", :"jobs";
SQL
done
