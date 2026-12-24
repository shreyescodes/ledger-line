-- Holds (Stage 3, ADR-0004 and ADR-0016). A hold reserves part of an account's available balance.
-- It creates no entries, so it can never unbalance the books.

-- The balance projection now also carries the sum of the account's ACTIVE holds, and the overdraft
-- rule moves from the ledger balance to the available one (ledger - held): a direct debit can't
-- spend money that a hold reserves, even if the application gets it wrong.
ALTER TABLE account_balance ADD COLUMN held bigint NOT NULL DEFAULT 0 CHECK (held >= 0);
ALTER TABLE account_balance DROP CONSTRAINT balance_not_overdrawn;
ALTER TABLE account_balance ADD CONSTRAINT balance_not_overdrawn
    CHECK (NOT non_negative OR raw_balance * normal_sign - held >= 0);

CREATE TABLE hold (
    id          uuid        PRIMARY KEY,
    tenant_id   uuid        NOT NULL,
    account_id  uuid        NOT NULL,
    currency    char(3)     NOT NULL,
    amount      bigint      NOT NULL CHECK (amount > 0),
    status      text        NOT NULL CHECK (status IN ('ACTIVE', 'CAPTURED', 'VOIDED', 'EXPIRED')),
    reference   text,
    created_at  timestamptz NOT NULL,
    -- Null means the hold never expires, which is what a payment the PSP may have seen needs (I15).
    expires_at  timestamptz,
    resolved_at timestamptz,
    -- The transaction that captured this hold. Unique: one transaction captures one hold.
    captured_by uuid        UNIQUE,
    FOREIGN KEY (account_id, tenant_id, currency) REFERENCES account (id, tenant_id, currency),
    FOREIGN KEY (captured_by, tenant_id) REFERENCES ledger_transaction (id, tenant_id),
    CONSTRAINT hold_resolved_with_a_time CHECK ((status = 'ACTIVE') = (resolved_at IS NULL)),
    CONSTRAINT hold_captured_by_a_transaction CHECK ((status = 'CAPTURED') = (captured_by IS NOT NULL)),
    CONSTRAINT hold_expires_only_if_it_can CHECK (status <> 'EXPIRED' OR expires_at IS NOT NULL)
);

CREATE INDEX hold_active_by_account_idx ON hold (account_id) WHERE status = 'ACTIVE';
CREATE INDEX hold_due_idx ON hold (expires_at) WHERE status = 'ACTIVE' AND expires_at IS NOT NULL;

-- I13: a hold is resolved exactly once, and nothing else about it ever changes.
CREATE FUNCTION hold_guard_change() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.status <> 'ACTIVE' THEN
        RAISE EXCEPTION 'hold % is already %', OLD.id, OLD.status
            USING ERRCODE = 'restrict_violation';
    END IF;
    IF NEW.status = 'ACTIVE'
        OR (NEW.id, NEW.tenant_id, NEW.account_id, NEW.currency, NEW.amount, NEW.reference, NEW.created_at,
            NEW.expires_at)
           IS DISTINCT FROM
           (OLD.id, OLD.tenant_id, OLD.account_id, OLD.currency, OLD.amount, OLD.reference, OLD.created_at,
            OLD.expires_at) THEN
        RAISE EXCEPTION 'hold % can only be resolved, not edited', OLD.id
            USING ERRCODE = 'restrict_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER hold_resolved_once BEFORE UPDATE ON hold
    FOR EACH ROW EXECUTE FUNCTION hold_guard_change();
CREATE TRIGGER hold_no_delete BEFORE DELETE ON hold
    FOR EACH ROW EXECUTE FUNCTION ledger_forbid_change();
CREATE TRIGGER hold_no_truncate BEFORE TRUNCATE ON hold
    FOR EACH STATEMENT EXECUTE FUNCTION ledger_forbid_change();

GRANT SELECT, INSERT ON hold TO ${app_role};
GRANT UPDATE (status, resolved_at, captured_by) ON hold TO ${app_role};
GRANT UPDATE (held) ON account_balance TO ${app_role};
