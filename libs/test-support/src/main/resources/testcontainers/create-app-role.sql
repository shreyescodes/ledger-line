-- Runs once when a test Postgres container starts. The service connects as app_user, and its jobs
-- that work across tenants as jobs_user. Both get only the privileges the migrations grant (see
-- ledger-service V4__app_role_privileges.sql and V10__tenant_isolation.sql).
CREATE ROLE app_user LOGIN PASSWORD 'app_password';
CREATE ROLE jobs_user LOGIN PASSWORD 'jobs_password';
