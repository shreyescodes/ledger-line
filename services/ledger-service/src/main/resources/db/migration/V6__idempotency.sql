-- The authoritative idempotency table (I6, I7, ADR-0015). A row is claimed, the request's work is
-- done and the response is stored, all in one database transaction. So a committed row is always
-- COMPLETED, and a crash leaves neither the row nor the work behind. While the first request runs,
-- a duplicate waits on this primary key.
CREATE TABLE idempotency_key (
    tenant_id         uuid        NOT NULL,
    key               text        NOT NULL CHECK (length(key) BETWEEN 1 AND 255),
    -- SHA-256 of the method, path and body: tells a retry from a key reused for something else.
    request_hash      bytea       NOT NULL CHECK (octet_length(request_hash) = 32),
    status            text        NOT NULL CHECK (status IN ('IN_PROGRESS', 'COMPLETED')),
    response_status   smallint,
    response_location text,
    -- text, not jsonb: a replay must return the same bytes, and jsonb reorders keys.
    response_body     text,
    created_at        timestamptz NOT NULL,
    expires_at        timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, key),
    CONSTRAINT completed_with_a_response CHECK (
        (status = 'COMPLETED') = (response_status IS NOT NULL AND response_body IS NOT NULL))
);

-- For the cleanup job.
CREATE INDEX idempotency_key_expiry_idx ON idempotency_key (expires_at);

-- Unlike ledger rows, these may be deleted: they are only needed while a client might still retry.
GRANT SELECT, INSERT, DELETE ON idempotency_key TO ${app_role};
GRANT UPDATE (status, response_status, response_location, response_body) ON idempotency_key TO ${app_role};
