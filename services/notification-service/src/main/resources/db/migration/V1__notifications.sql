-- New sessions in this database run in UTC (invariant I10).
ALTER DATABASE ${flyway:database} SET timezone TO 'UTC';

-- Ids of the events this service has handled, written in the same transaction as their effect
-- (invariant I8, ADR-0019). A repeated event finds its row here and does nothing.
CREATE TABLE inbox (
    consumer     text        NOT NULL,
    event_id     uuid        NOT NULL,
    tenant_id    uuid        NOT NULL,
    event_type   text        NOT NULL,
    processed_at timestamptz NOT NULL,
    PRIMARY KEY (consumer, event_id)
);

-- For the cleanup job.
CREATE INDEX inbox_processed_idx ON inbox (processed_at);

-- What to tell account holders. Stage 5 sends these to merchants as signed webhooks.
-- There is deliberately no unique key on the event: the inbox alone keeps repeats out, and the
-- tests count these rows to prove that it does.
CREATE TABLE notification (
    id             uuid        PRIMARY KEY,
    tenant_id      uuid        NOT NULL,
    account_id     uuid        NOT NULL,
    kind           text        NOT NULL CHECK (kind IN ('MONEY_IN', 'MONEY_OUT')),
    amount         bigint      NOT NULL CHECK (amount > 0),
    currency       char(3)     NOT NULL CHECK (currency ~ '^[A-Z]{3}$'),
    transaction_id uuid        NOT NULL,
    reference      text,
    occurred_at    timestamptz NOT NULL,
    created_at     timestamptz NOT NULL
);

CREATE INDEX notification_account_idx ON notification (tenant_id, account_id, occurred_at);
