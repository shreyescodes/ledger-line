-- Tenants are kept apart by the database itself (Stage 7, I9, ADR-0028), and the service stops using
-- the owner's role (ADR-0029). See ledger-service V10__tenant_isolation.sql for the reasoning.

CREATE FUNCTION current_tenant() RETURNS uuid
    LANGUAGE sql STABLE PARALLEL SAFE
    RETURN current_setting('app.tenant_id')::uuid;

DO $$
DECLARE
    protected text;
BEGIN
    FOREACH protected IN ARRAY ARRAY['inbox', 'notification'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', protected);
        EXECUTE format('CREATE POLICY own_tenant ON %I TO ${app_role} '
                       'USING (tenant_id = current_tenant()) WITH CHECK (tenant_id = current_tenant())', protected);
        EXECUTE format('CREATE POLICY every_tenant ON %I TO ${jobs_role} USING (true)', protected);
    END LOOP;
END;
$$;

GRANT USAGE ON SCHEMA public TO ${app_role}, ${jobs_role};
-- INSERT ... ON CONFLICT (columns) also needs the right to read those columns.
GRANT SELECT, INSERT ON inbox, notification TO ${app_role};

-- Forgetting old events. SELECT ... FOR UPDATE needs the right to update a column; this one only
-- decides when an event may be forgotten.
GRANT SELECT, UPDATE (processed_at), DELETE ON inbox TO ${jobs_role};
