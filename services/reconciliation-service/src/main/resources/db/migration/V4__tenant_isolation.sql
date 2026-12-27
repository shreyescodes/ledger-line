-- Tenants are kept apart by the database itself (Stage 7, I9, ADR-0028), and the service stops using
-- the owner's role (ADR-0029). See ledger-service V10__tenant_isolation.sql for the reasoning.

CREATE FUNCTION current_tenant() RETURNS uuid
    LANGUAGE sql STABLE PARALLEL SAFE
    RETURN current_setting('app.tenant_id')::uuid;

-- Some tables only knew their tenant through another one. A policy needs it on the row itself. New
-- rows get it from the scope they are written in: Spring Batch, for one, doesn't know the column.
ALTER TABLE settlement_break ADD UNIQUE (tenant_id, id);
DROP INDEX settlement_break_list_idx;
ALTER TABLE ledger_posting ADD UNIQUE (tenant_id, id);

ALTER TABLE break_amount ADD COLUMN tenant_id uuid;
UPDATE break_amount a SET tenant_id = b.tenant_id FROM settlement_break b WHERE b.id = a.break_id;

ALTER TABLE break_event ADD COLUMN tenant_id uuid;
ALTER TABLE break_event DISABLE TRIGGER break_event_is_append_only;
UPDATE break_event e SET tenant_id = b.tenant_id FROM settlement_break b WHERE b.id = e.break_id;
ALTER TABLE break_event ENABLE TRIGGER break_event_is_append_only;

ALTER TABLE ledger_posting_entry ADD COLUMN tenant_id uuid;
UPDATE ledger_posting_entry e SET tenant_id = p.tenant_id FROM ledger_posting p WHERE p.id = e.posting_id;

-- Spring Batch's tables: the tenant is a parameter of every job we start.
ALTER TABLE batch_job_instance ADD COLUMN tenant_id uuid;
ALTER TABLE batch_job_execution ADD COLUMN tenant_id uuid;
ALTER TABLE batch_job_execution_params ADD COLUMN tenant_id uuid;
ALTER TABLE batch_job_execution_context ADD COLUMN tenant_id uuid;
ALTER TABLE batch_step_execution ADD COLUMN tenant_id uuid;
ALTER TABLE batch_step_execution_context ADD COLUMN tenant_id uuid;
UPDATE batch_job_execution e SET tenant_id = p.parameter_value::uuid
FROM batch_job_execution_params p WHERE p.job_execution_id = e.job_execution_id AND p.parameter_name = 'tenant';
UPDATE batch_job_instance i SET tenant_id = e.tenant_id
FROM batch_job_execution e WHERE e.job_instance_id = i.job_instance_id;
UPDATE batch_job_execution_params p SET tenant_id = e.tenant_id
FROM batch_job_execution e WHERE e.job_execution_id = p.job_execution_id;
UPDATE batch_job_execution_context c SET tenant_id = e.tenant_id
FROM batch_job_execution e WHERE e.job_execution_id = c.job_execution_id;
UPDATE batch_step_execution s SET tenant_id = e.tenant_id
FROM batch_job_execution e WHERE e.job_execution_id = s.job_execution_id;
UPDATE batch_step_execution_context c SET tenant_id = s.tenant_id
FROM batch_step_execution s WHERE s.step_execution_id = c.step_execution_id;
-- An instance that was never executed: the service died between the two. It has no parameters to say
-- whose it is, and nothing depends on it, because the next run makes a new one.
DELETE FROM batch_job_instance i
WHERE NOT EXISTS (SELECT 1 FROM batch_job_execution e WHERE e.job_instance_id = i.job_instance_id);

DO $$
DECLARE
    filled text;
BEGIN
    FOREACH filled IN ARRAY ARRAY['break_amount', 'break_event', 'ledger_posting_entry', 'batch_job_instance',
                                  'batch_job_execution', 'batch_job_execution_params',
                                  'batch_job_execution_context', 'batch_step_execution',
                                  'batch_step_execution_context'] LOOP
        EXECUTE format('ALTER TABLE %I ALTER COLUMN tenant_id SET NOT NULL, '
                       'ALTER COLUMN tenant_id SET DEFAULT current_tenant()', filled);
    END LOOP;
END;
$$;

-- Foreign keys are checked with the owner's rights, so row-level security doesn't apply to them. Only
-- a key that includes the tenant keeps a request from pointing at another tenant's break or posting.
ALTER TABLE break_amount
    DROP CONSTRAINT break_amount_break_id_fkey,
    ADD FOREIGN KEY (tenant_id, break_id) REFERENCES settlement_break (tenant_id, id);
ALTER TABLE break_event
    DROP CONSTRAINT break_event_break_id_fkey,
    ADD FOREIGN KEY (tenant_id, break_id) REFERENCES settlement_break (tenant_id, id);
ALTER TABLE settlement_break
    DROP CONSTRAINT settlement_break_related_break_id_fkey,
    ADD FOREIGN KEY (tenant_id, related_break_id) REFERENCES settlement_break (tenant_id, id);
ALTER TABLE ledger_posting
    DROP CONSTRAINT ledger_posting_break_id_fkey,
    ADD FOREIGN KEY (tenant_id, break_id) REFERENCES settlement_break (tenant_id, id);
ALTER TABLE ledger_posting_entry
    DROP CONSTRAINT ledger_posting_entry_posting_id_fkey,
    ADD FOREIGN KEY (tenant_id, posting_id) REFERENCES ledger_posting (tenant_id, id);

DO $$
DECLARE
    protected text;
BEGIN
    FOREACH protected IN ARRAY ARRAY['settlement_day', 'settlement_line', 'book_item', 'settlement_break',
                                     'break_amount', 'break_event', 'ledger_posting', 'ledger_posting_entry',
                                     'settlement_total', 'batch_job_instance', 'batch_job_execution',
                                     'batch_job_execution_params', 'batch_job_execution_context',
                                     'batch_step_execution', 'batch_step_execution_context'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', protected);
        EXECUTE format('CREATE POLICY own_tenant ON %I TO ${app_role} '
                       'USING (tenant_id = current_tenant()) WITH CHECK (tenant_id = current_tenant())', protected);
        EXECUTE format('CREATE POLICY every_tenant ON %I TO ${jobs_role} USING (true)', protected);
    END LOOP;
END;
$$;

GRANT USAGE ON SCHEMA public TO ${app_role}, ${jobs_role};

-- What the two sides said can't be changed, only what we make of it. Nothing is ever deleted.
GRANT SELECT, INSERT ON settlement_day, settlement_line, book_item, settlement_break, break_amount, break_event,
    ledger_posting, ledger_posting_entry, settlement_total TO ${app_role};
GRANT UPDATE (state, failure, finished_at, file_sha256, file_lines, unresolved_payments)
    ON settlement_day TO ${app_role};
GRANT UPDATE (match_key, outlook, outlook_note, state, transaction_id) ON settlement_line TO ${app_role};
GRANT UPDATE (state) ON book_item TO ${app_role};
GRANT UPDATE (reason, state, match_key, line_day, line_number, transaction_id, book_currency, explanation,
              related_break_id, resolution, resolved_by, resolution_note, resolved_at)
    ON settlement_break TO ${app_role};
GRANT UPDATE (state, ledger_transaction_id, refusal, finished_at) ON ledger_posting TO ${app_role};

-- Spring Batch keeps its own records, as part of the tenant's run.
GRANT SELECT, INSERT ON batch_job_instance, batch_job_execution_params TO ${app_role};
GRANT SELECT, INSERT, UPDATE ON batch_job_execution, batch_job_execution_context, batch_step_execution,
    batch_step_execution_context TO ${app_role};
GRANT USAGE ON batch_job_instance_seq, batch_job_execution_seq, batch_step_execution_seq TO ${app_role};

-- The jobs role looks for resolutions that were interrupted. ${app_role} finishes them, each in its
-- own tenant's scope.
GRANT SELECT ON ledger_posting, ledger_posting_entry TO ${jobs_role};
