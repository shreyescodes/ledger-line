-- A merchant asks a customer for money, and the customer decides (Stage 5b, ADR-0034).
CREATE TABLE collect_request (
    id            uuid        PRIMARY KEY,
    tenant_id     uuid        NOT NULL,
    -- The address that was asked, and the wallet and the merchant's account behind the request.
    payer_address uuid        NOT NULL,
    payer_account uuid        NOT NULL,
    payee_account uuid        NOT NULL CHECK (payee_account <> payer_account),
    amount        bigint      NOT NULL CHECK (amount > 0),
    currency      text        NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    reference     text        CHECK (reference ~ '^[A-Za-z0-9_-]{1,64}$'),
    created_at    timestamptz NOT NULL,
    expires_at    timestamptz NOT NULL CHECK (expires_at > created_at),

    state         text        NOT NULL CHECK (state IN ('REQUESTED', 'APPROVED', 'DECLINED', 'EXPIRED')),
    state_since   timestamptz NOT NULL,
    -- The payment that the approval started. It can still fail; the request stays APPROVED then.
    payment_id    uuid,

    UNIQUE (tenant_id, id),
    UNIQUE (tenant_id, payment_id),
    FOREIGN KEY (tenant_id, payer_address) REFERENCES payment_address (tenant_id, id),
    FOREIGN KEY (tenant_id, payment_id) REFERENCES payment (tenant_id, id),
    CONSTRAINT approved_with_a_payment CHECK ((state = 'APPROVED') = (payment_id IS NOT NULL)),
    CONSTRAINT decided_in_time CHECK (state NOT IN ('APPROVED', 'DECLINED') OR state_since < expires_at),
    CONSTRAINT expired_on_time CHECK (state <> 'EXPIRED' OR state_since = expires_at)
);
-- What a customer still has to decide, and what has run out.
CREATE INDEX collect_request_open_idx ON collect_request (tenant_id, payer_account, id) WHERE state = 'REQUESTED';
CREATE INDEX collect_request_overdue_idx ON collect_request (expires_at) WHERE state = 'REQUESTED';

CREATE FUNCTION collect_request_guard() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.state <> 'REQUESTED' THEN
            RAISE EXCEPTION 'a collect request starts as REQUESTED, not %', NEW.state USING ERRCODE = 'check_violation';
        END IF;
        RETURN NEW;
    END IF;
    IF OLD.state <> 'REQUESTED' THEN
        RAISE EXCEPTION 'collect request % is % for good', OLD.id, OLD.state USING ERRCODE = 'check_violation';
    END IF;
    IF (NEW.id, NEW.tenant_id, NEW.payer_address, NEW.payer_account, NEW.payee_account, NEW.amount, NEW.currency,
        NEW.reference, NEW.created_at, NEW.expires_at)
       IS DISTINCT FROM
       (OLD.id, OLD.tenant_id, OLD.payer_address, OLD.payer_account, OLD.payee_account, OLD.amount, OLD.currency,
        OLD.reference, OLD.created_at, OLD.expires_at) THEN
        RAISE EXCEPTION 'what collect request % asks for can''t change', OLD.id USING ERRCODE = 'restrict_violation';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER collect_request_guard BEFORE INSERT OR UPDATE ON collect_request
    FOR EACH ROW EXECUTE FUNCTION collect_request_guard();
CREATE TRIGGER collect_request_keep BEFORE DELETE OR TRUNCATE ON collect_request
    FOR EACH STATEMENT EXECUTE FUNCTION payment_forbid_change();

ALTER TABLE collect_request ENABLE ROW LEVEL SECURITY;
CREATE POLICY own_tenant ON collect_request TO ${app_role}
    USING (tenant_id = current_tenant()) WITH CHECK (tenant_id = current_tenant());
CREATE POLICY every_tenant ON collect_request TO ${jobs_role} USING (true);

GRANT SELECT, INSERT, UPDATE (state, state_since, payment_id) ON collect_request TO ${app_role};
-- The jobs role only finds what has run out. ${app_role} then closes it, one tenant at a time.
GRANT SELECT ON collect_request TO ${jobs_role};
