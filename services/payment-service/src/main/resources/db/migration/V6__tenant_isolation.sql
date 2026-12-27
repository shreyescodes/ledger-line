-- Tenants are kept apart by the database itself (Stage 7, I9, ADR-0028), and the service stops using
-- the owner's role (ADR-0029). See ledger-service V10__tenant_isolation.sql for the reasoning.

CREATE FUNCTION current_tenant() RETURNS uuid
    LANGUAGE sql STABLE PARALLEL SAFE
    RETURN current_setting('app.tenant_id')::uuid;

-- Two tables only knew their tenant through the payment. A policy needs it on the row itself.
ALTER TABLE payment_transition ADD COLUMN tenant_id uuid;
ALTER TABLE payment_transition DISABLE TRIGGER payment_transition_immutable;
UPDATE payment_transition t SET tenant_id = p.tenant_id FROM payment p WHERE p.id = t.payment_id;
ALTER TABLE payment_transition ENABLE TRIGGER payment_transition_immutable;
ALTER TABLE payment_transition
    ALTER COLUMN tenant_id SET NOT NULL,
    DROP CONSTRAINT payment_transition_payment_id_fkey,
    ADD FOREIGN KEY (tenant_id, payment_id) REFERENCES payment (tenant_id, id);

-- Null for an event about a payment we don't have: then we can't tell whose it is.
ALTER TABLE webhook_event ADD COLUMN tenant_id uuid;
UPDATE webhook_event e SET tenant_id = p.tenant_id FROM payment p WHERE p.id = e.payment_id;

-- Foreign keys are checked with the owner's rights, so row-level security doesn't apply to them. Only
-- a key that includes the tenant keeps a request from pointing at another tenant's payment.
ALTER TABLE payment_request
    DROP CONSTRAINT payment_request_payment_id_fkey,
    ADD FOREIGN KEY (tenant_id, payment_id) REFERENCES payment (tenant_id, id);

-- SECURITY DEFINER: runs with the owner's rights. So the service can read a payment's history but
-- can't write to it, not even by mistake; only this trigger does.
CREATE OR REPLACE FUNCTION payment_record_transition() RETURNS trigger
    LANGUAGE plpgsql SECURITY DEFINER SET search_path = public, pg_temp AS $$
BEGIN
    INSERT INTO payment_transition (tenant_id, payment_id, from_state, to_state, cause, occurred_at)
    VALUES (NEW.tenant_id, NEW.id, CASE WHEN TG_OP = 'UPDATE' THEN OLD.state END, NEW.state, NEW.cause,
            NEW.state_since);
    RETURN NULL;
END;
$$;

DO $$
DECLARE
    protected text;
BEGIN
    FOREACH protected IN ARRAY ARRAY['payment', 'payment_transition', 'payment_request', 'incident',
                                     'webhook_event', 'chargeback', 'outbox'] LOOP
        EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', protected);
        EXECUTE format('CREATE POLICY own_tenant ON %I TO ${app_role} '
                       'USING (tenant_id = current_tenant()) WITH CHECK (tenant_id = current_tenant())', protected);
        EXECUTE format('CREATE POLICY every_tenant ON %I TO ${jobs_role} USING (true)', protected);
    END LOOP;
END;
$$;

GRANT USAGE ON SCHEMA public TO ${app_role}, ${jobs_role};

-- What a payment is for can't change. payment_guard() says so for everyone; this says so again.
GRANT SELECT, INSERT ON payment TO ${app_role};
GRANT UPDATE (state, cause, state_since, cleared, hold_id, psp_ref, transaction_id, failure_code, valid_until,
              attempts, next_attempt_at, escalated_at) ON payment TO ${app_role};
GRANT SELECT ON payment_transition TO ${app_role};
GRANT SELECT, INSERT ON payment_request, chargeback, incident, webhook_event TO ${app_role};
GRANT UPDATE (response_status, response_location, response_body) ON payment_request TO ${app_role};
GRANT UPDATE (state, attempts, next_attempt_at) ON chargeback TO ${app_role};
GRANT INSERT ON outbox TO ${app_role};

-- The jobs role takes payments and chargebacks that are due, which means moving their next attempt.
-- The work itself is done as ${app_role}, one tenant at a time.
GRANT SELECT, UPDATE (next_attempt_at) ON payment, chargeback TO ${jobs_role};
-- The same rules for everyone, and no tenant's data. payment_guard() reads them on every change.
GRANT SELECT ON payment_state_rule TO ${app_role}, ${jobs_role};
-- Webhooks about payments we don't have belong to no tenant, so ${app_role} can't record them.
GRANT INSERT ON webhook_event, incident TO ${jobs_role};
GRANT SELECT ON incident TO ${jobs_role};
-- Cleanup. SELECT ... FOR UPDATE needs the right to update a column; this one is only an age.
GRANT SELECT, UPDATE (created_at), DELETE ON payment_request TO ${jobs_role};
GRANT SELECT, DELETE ON webhook_event TO ${jobs_role};
GRANT SELECT, UPDATE (published_at), DELETE ON outbox TO ${jobs_role};
