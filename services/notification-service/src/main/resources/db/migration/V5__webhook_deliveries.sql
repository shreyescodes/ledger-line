-- One row for each event and each endpoint that should hear about it (Stage 5b, ADR-0035). It is
-- written in the transaction that marks the event as handled, so a crash can't lose it.
CREATE TABLE webhook_delivery (
    id              uuid        PRIMARY KEY,
    tenant_id       uuid        NOT NULL,
    endpoint_id     uuid        NOT NULL,
    -- Goes out as webhook-id, the same in every attempt, so receivers can recognise a repeat.
    event_id        uuid        NOT NULL,
    event_type      text        NOT NULL,
    -- Exactly what is sent and signed. Text and not jsonb, which would change the bytes.
    body            text        NOT NULL,
    created_at      timestamptz NOT NULL,

    -- DEAD: given up after the last attempt. The merchant can have it sent again.
    state           text        NOT NULL CHECK (state IN ('PENDING', 'DELIVERED', 'DEAD')),
    state_since     timestamptz NOT NULL,
    attempts        integer     NOT NULL CHECK (attempts >= 0),
    -- While somebody is sending it, this is when others may assume that they crashed.
    next_attempt_at timestamptz,
    -- What came back last: a status such as '500', or 'timeout'.
    last_answer     text,

    UNIQUE (endpoint_id, event_id),
    FOREIGN KEY (tenant_id, endpoint_id) REFERENCES webhook_endpoint (tenant_id, id),
    CONSTRAINT pending_has_a_next_attempt CHECK ((state = 'PENDING') = (next_attempt_at IS NOT NULL))
);
-- What is due, for each endpoint by itself.
CREATE INDEX webhook_delivery_due_idx ON webhook_delivery (endpoint_id, next_attempt_at) WHERE state = 'PENDING';
-- For merchants who look through their deliveries, and for the cleanup.
CREATE INDEX webhook_delivery_list_idx ON webhook_delivery (tenant_id, endpoint_id, id);
CREATE INDEX webhook_delivery_created_idx ON webhook_delivery (created_at);

ALTER TABLE webhook_delivery ENABLE ROW LEVEL SECURITY;
CREATE POLICY own_tenant ON webhook_delivery TO ${app_role}
    USING (tenant_id = current_tenant()) WITH CHECK (tenant_id = current_tenant());
CREATE POLICY every_tenant ON webhook_delivery TO ${jobs_role} USING (true);

-- What is sent never changes, only how far it got.
GRANT SELECT, INSERT, UPDATE (state, state_since, attempts, next_attempt_at, last_answer)
    ON webhook_delivery TO ${app_role};
-- The jobs role takes what is due, and deletes what is old.
GRANT SELECT, UPDATE (next_attempt_at), DELETE ON webhook_delivery TO ${jobs_role};
