-- Tenants are kept apart by the database itself (Stage 7, I9, ADR-0028). Until now every query had
-- to remember its "WHERE tenant_id = ...". From here on Postgres adds that condition to all of them,
-- so a query that forgets it still sees one tenant's rows only.

-- The tenant this connection works for. The service sets it each time it borrows a connection
-- (TenantDataSource). If no tenant is set the cast fails, and so does the query: an error is safer
-- than an empty answer that looks like "nothing there".
CREATE FUNCTION current_tenant() RETURNS uuid
    LANGUAGE sql STABLE PARALLEL SAFE
    RETURN current_setting('app.tenant_id')::uuid;

-- ${app_role} serves requests: one tenant at a time. ${jobs_role} looks for work across all tenants
-- (ADR-0029). The owner, which runs migrations, isn't subject to the policies.
DO $$
DECLARE
    protected text;
BEGIN
    FOREACH protected IN ARRAY ARRAY['account', 'account_balance', 'ledger_transaction', 'entry', 'hold',
                                     'idempotency_key', 'outbox'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', protected);
        EXECUTE format('CREATE POLICY own_tenant ON %I TO ${app_role} '
                       'USING (tenant_id = current_tenant()) WITH CHECK (tenant_id = current_tenant())', protected);
        EXECUTE format('CREATE POLICY every_tenant ON %I TO ${jobs_role} USING (true)', protected);
    END LOOP;
END;
$$;

GRANT USAGE ON SCHEMA public TO ${jobs_role};
-- The invariant verifier reads everyone's books, and the expiry job looks for holds that are due.
-- It releases them as ${app_role}, one tenant at a time.
GRANT SELECT ON account_balance, entry, hold TO ${jobs_role};

-- The relay and the cleanup of the outbox now belong to the jobs role. Requests only add events.
REVOKE SELECT, UPDATE (published_at), DELETE ON outbox FROM ${app_role};
GRANT SELECT, UPDATE (published_at), DELETE ON outbox TO ${jobs_role};

-- So does forgetting old idempotency keys. SELECT ... FOR UPDATE needs the right to update a column;
-- this one only decides when a key may be forgotten.
REVOKE DELETE ON idempotency_key FROM ${app_role};
GRANT SELECT, UPDATE (expires_at), DELETE ON idempotency_key TO ${jobs_role};
