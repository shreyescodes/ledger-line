-- Payments and their saga (Stage 5, DOMAIN.md §7, ADR-0020).

-- The only transitions there are (I14). PaymentState in the code has the same list; a test compares them.
CREATE TABLE payment_state_rule (
    from_state text NOT NULL,
    to_state   text NOT NULL,
    PRIMARY KEY (from_state, to_state)
);
INSERT INTO payment_state_rule (from_state, to_state) VALUES
    ('INITIATED', 'FUNDS_HELD'), ('INITIATED', 'PSP_SUBMITTED'), ('INITIATED', 'PENDING_PSP'), ('INITIATED', 'FAILED'),
    ('FUNDS_HELD', 'PSP_SUBMITTED'), ('FUNDS_HELD', 'PENDING_PSP'),
    ('PENDING_PSP', 'PSP_SUBMITTED'), ('PENDING_PSP', 'COMPENSATING'), ('PENDING_PSP', 'FAILED'),
    ('PSP_SUBMITTED', 'PSP_CONFIRMED'), ('PSP_SUBMITTED', 'PSP_UNKNOWN'), ('PSP_SUBMITTED', 'PENDING_PSP'),
    ('PSP_SUBMITTED', 'COMPENSATING'), ('PSP_SUBMITTED', 'FAILED'),
    ('PSP_UNKNOWN', 'PSP_CONFIRMED'), ('PSP_UNKNOWN', 'COMPENSATING'), ('PSP_UNKNOWN', 'FAILED'),
    ('PSP_CONFIRMED', 'POSTED'),
    ('POSTED', 'COMPLETED'),
    ('COMPENSATING', 'COMPENSATED');

CREATE TABLE payment (
    id              uuid        PRIMARY KEY,
    tenant_id       uuid        NOT NULL,
    type            text        NOT NULL,
    -- Accounts in the ledger's database. Null means the money comes from, or goes, outside.
    payer_account   uuid,
    payee_account   uuid,
    amount          bigint      NOT NULL CHECK (amount > 0),
    fee             bigint      NOT NULL CHECK (fee BETWEEN 0 AND amount),
    currency        text        NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    refund_of       uuid,
    reference       text        CHECK (reference ~ '^[A-Za-z0-9_-]{1,64}$'),
    created_at      timestamptz NOT NULL,

    state           text        NOT NULL,
    cause           text        NOT NULL,
    state_since     timestamptz NOT NULL,
    cleared         boolean     NOT NULL,
    hold_id         uuid,
    psp_ref         text,
    transaction_id  uuid,
    failure_code    text,
    valid_until     timestamptz,
    attempts        integer     NOT NULL,
    -- When somebody should look at this payment again. Whoever takes it moves this forward first,
    -- which works as a lease: if they crash, the payment becomes due again by itself.
    next_attempt_at timestamptz,
    escalated_at    timestamptz,

    UNIQUE (tenant_id, id),
    FOREIGN KEY (tenant_id, refund_of) REFERENCES payment (tenant_id, id),
    CONSTRAINT ends_fit_the_type CHECK (CASE type
        WHEN 'TOP_UP'  THEN payer_account IS NULL AND payee_account IS NOT NULL
        WHEN 'P2P'     THEN payer_account IS NOT NULL AND payee_account IS NOT NULL
        WHEN 'PAYMENT' THEN payee_account IS NOT NULL
        WHEN 'REFUND'  THEN payer_account IS NOT NULL
        WHEN 'PAYOUT'  THEN payer_account IS NOT NULL AND payee_account IS NULL
        ELSE false END),
    CONSTRAINT refund_names_its_payment CHECK ((type = 'REFUND') = (refund_of IS NOT NULL)),
    -- Money in our books is held from before the PSP is asked until the payment is posted or given back.
    CONSTRAINT funds_held_when_needed CHECK (CASE
        WHEN state IN ('INITIATED', 'FAILED') THEN hold_id IS NULL
        WHEN state IN ('FUNDS_HELD', 'COMPENSATING', 'COMPENSATED') THEN hold_id IS NOT NULL
        ELSE (hold_id IS NOT NULL) = (payer_account IS NOT NULL) END),
    CONSTRAINT posted_with_a_transaction CHECK (
        (state IN ('POSTED', 'COMPLETED')) = (transaction_id IS NOT NULL)),
    CONSTRAINT failed_with_a_code CHECK (
        (state IN ('COMPENSATING', 'COMPENSATED', 'FAILED')) = (failure_code IS NOT NULL)),
    CONSTRAINT asked_with_a_deadline CHECK (state NOT IN ('PSP_SUBMITTED', 'PSP_UNKNOWN') OR valid_until IS NOT NULL),
    CONSTRAINT final_means_done CHECK (
        state NOT IN ('COMPLETED', 'COMPENSATED', 'FAILED') OR next_attempt_at IS NULL)
);

CREATE INDEX payment_due_idx ON payment (next_attempt_at)
    WHERE next_attempt_at IS NOT NULL AND state <> 'PENDING_PSP';
-- Payments waiting for the PSP, oldest first.
CREATE INDEX payment_queue_idx ON payment (created_at) WHERE state = 'PENDING_PSP';
CREATE INDEX payment_refund_idx ON payment (tenant_id, refund_of) WHERE refund_of IS NOT NULL;

-- Every transition with its time and cause. Written by a trigger, so there can't be one without a record.
CREATE TABLE payment_transition (
    seq         bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    payment_id  uuid        NOT NULL REFERENCES payment (id),
    from_state  text,
    to_state    text        NOT NULL,
    cause       text        NOT NULL,
    occurred_at timestamptz NOT NULL
);
CREATE INDEX payment_transition_payment_idx ON payment_transition (payment_id, seq);

CREATE FUNCTION payment_guard() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.state <> 'INITIATED' THEN
            RAISE EXCEPTION 'a payment starts as INITIATED, not %', NEW.state USING ERRCODE = 'check_violation';
        END IF;
        RETURN NEW;
    END IF;
    IF (NEW.id, NEW.tenant_id, NEW.type, NEW.payer_account, NEW.payee_account, NEW.amount, NEW.fee, NEW.currency,
        NEW.refund_of, NEW.reference, NEW.created_at)
       IS DISTINCT FROM
       (OLD.id, OLD.tenant_id, OLD.type, OLD.payer_account, OLD.payee_account, OLD.amount, OLD.fee, OLD.currency,
        OLD.refund_of, OLD.reference, OLD.created_at) THEN
        RAISE EXCEPTION 'what payment % is for can''t change', OLD.id USING ERRCODE = 'restrict_violation';
    END IF;
    IF NEW.state <> OLD.state AND NOT EXISTS (
            SELECT FROM payment_state_rule WHERE from_state = OLD.state AND to_state = NEW.state) THEN
        RAISE EXCEPTION 'payment % can''t go from % to %', OLD.id, OLD.state, NEW.state
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER payment_guard BEFORE INSERT OR UPDATE ON payment
    FOR EACH ROW EXECUTE FUNCTION payment_guard();

CREATE FUNCTION payment_record_transition() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    INSERT INTO payment_transition (payment_id, from_state, to_state, cause, occurred_at)
    VALUES (NEW.id, CASE WHEN TG_OP = 'UPDATE' THEN OLD.state END, NEW.state, NEW.cause, NEW.state_since);
    RETURN NULL;
END;
$$;
CREATE TRIGGER payment_created AFTER INSERT ON payment
    FOR EACH ROW EXECUTE FUNCTION payment_record_transition();
CREATE TRIGGER payment_moved AFTER UPDATE ON payment
    FOR EACH ROW WHEN (OLD.state <> NEW.state) EXECUTE FUNCTION payment_record_transition();

CREATE FUNCTION payment_forbid_change() RETURNS trigger
    LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% on % is not allowed', TG_OP, TG_TABLE_NAME USING ERRCODE = 'restrict_violation';
END;
$$;
CREATE TRIGGER payment_transition_immutable BEFORE UPDATE OR DELETE OR TRUNCATE ON payment_transition
    FOR EACH STATEMENT EXECUTE FUNCTION payment_forbid_change();
CREATE TRIGGER payment_keep BEFORE DELETE OR TRUNCATE ON payment
    FOR EACH STATEMENT EXECUTE FUNCTION payment_forbid_change();

-- Idempotency keys of the public API (I6, ADR-0023). The key and the payment are saved together. The
-- response comes later, because the PSP is asked in between. The first one saved is final.
CREATE TABLE payment_request (
    tenant_id         uuid        NOT NULL,
    key               text        NOT NULL CHECK (length(key) BETWEEN 1 AND 255),
    request_hash      bytea       NOT NULL CHECK (octet_length(request_hash) = 32),
    -- Null if the request was refused before there was a payment.
    payment_id        uuid        REFERENCES payment (id),
    response_status   smallint,
    response_location text,
    response_body     text,
    created_at        timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, key),
    CONSTRAINT status_and_body_together CHECK ((response_status IS NULL) = (response_body IS NULL)),
    CONSTRAINT payment_or_refusal CHECK (payment_id IS NOT NULL OR response_body IS NOT NULL)
);
CREATE INDEX payment_request_age_idx ON payment_request (created_at);

-- Things that don't add up. The service opens them and never guesses; a person resolves them.
CREATE TABLE incident (
    id          bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id   uuid,
    subject     uuid        NOT NULL,
    kind        text        NOT NULL,
    detail      text        NOT NULL,
    opened_at   timestamptz NOT NULL,
    resolved_at timestamptz,
    resolution  text,
    CONSTRAINT resolved_with_a_reason CHECK ((resolved_at IS NULL) = (resolution IS NULL))
);
-- The same problem reported again is still one incident.
CREATE UNIQUE INDEX incident_open_idx ON incident (subject, kind) WHERE resolved_at IS NULL;
