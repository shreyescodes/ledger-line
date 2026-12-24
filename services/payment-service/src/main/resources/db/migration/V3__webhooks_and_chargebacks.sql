-- What the PSP tells us by itself (Stage 5, ADR-0022).

-- Webhook events that were handled, so that a repeated one does nothing.
CREATE TABLE webhook_event (
    id          uuid        PRIMARY KEY,
    type        text        NOT NULL,
    payment_id  uuid        NOT NULL,
    received_at timestamptz NOT NULL
);
CREATE INDEX webhook_event_age_idx ON webhook_event (received_at);

CREATE TABLE chargeback (
    -- The PSP's id. A chargeback that arrives again, even in a new event, is still the same one.
    id              uuid        PRIMARY KEY,
    tenant_id       uuid        NOT NULL,
    payment_id      uuid        NOT NULL,
    amount          bigint      NOT NULL CHECK (amount > 0),
    fee             bigint      NOT NULL CHECK (fee >= 0),
    currency        text        NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    state           text        NOT NULL CHECK (state IN ('RECEIVED', 'POSTED', 'NEEDS_REVIEW')),
    received_at     timestamptz NOT NULL,
    attempts        integer     NOT NULL,
    next_attempt_at timestamptz,
    FOREIGN KEY (tenant_id, payment_id) REFERENCES payment (tenant_id, id),
    CONSTRAINT waiting_until_done CHECK ((state = 'RECEIVED') = (next_attempt_at IS NOT NULL))
);
CREATE INDEX chargeback_payment_idx ON chargeback (tenant_id, payment_id);
CREATE INDEX chargeback_due_idx ON chargeback (next_attempt_at) WHERE next_attempt_at IS NOT NULL;
