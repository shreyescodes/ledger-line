-- The tables this library expects. Every service that uses it creates its own copy in a migration
-- (ADR-0009): see ledger-service V7__outbox.sql and notification-service V1__notifications.sql.
CREATE TABLE outbox (
    seq          bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    event_id     uuid        NOT NULL UNIQUE,
    tenant_id    uuid        NOT NULL,
    topic        text        NOT NULL,
    event_key    text        NOT NULL,
    event_type   text        NOT NULL,
    payload      text        NOT NULL,
    occurred_at  timestamptz NOT NULL,
    published_at timestamptz
);

CREATE TABLE inbox (
    consumer     text        NOT NULL,
    event_id     uuid        NOT NULL,
    tenant_id    uuid        NOT NULL,
    event_type   text        NOT NULL,
    processed_at timestamptz NOT NULL,
    PRIMARY KEY (consumer, event_id)
);

-- What the tests' consumers do. Deliberately without a unique key, so a repeated effect shows.
CREATE TABLE effect (
    event_id uuid NOT NULL
);

-- Stands in for the row that orders a key's events, like an account's balance.
CREATE TABLE subject (
    id      text   PRIMARY KEY,
    version bigint NOT NULL
);
