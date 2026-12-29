-- The tables this library expects, protected the way every service's migrations do it (ADR-0028). Every service that uses it creates its own copy in a migration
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
    published_at timestamptz,
    traceparent  text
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

CREATE FUNCTION current_tenant() RETURNS uuid
    LANGUAGE sql STABLE PARALLEL SAFE
    RETURN current_setting('app.tenant_id')::uuid;

ALTER TABLE outbox ENABLE ROW LEVEL SECURITY;
CREATE POLICY own_tenant ON outbox TO app_user
    USING (tenant_id = current_tenant()) WITH CHECK (tenant_id = current_tenant());
CREATE POLICY every_tenant ON outbox TO jobs_user USING (true);
GRANT INSERT ON outbox TO app_user;
GRANT SELECT, UPDATE (published_at), DELETE ON outbox TO jobs_user;

ALTER TABLE inbox ENABLE ROW LEVEL SECURITY;
CREATE POLICY own_tenant ON inbox TO app_user
    USING (tenant_id = current_tenant()) WITH CHECK (tenant_id = current_tenant());
CREATE POLICY every_tenant ON inbox TO jobs_user USING (true);
GRANT SELECT, INSERT ON inbox TO app_user;
GRANT SELECT, UPDATE (processed_at), DELETE ON inbox TO jobs_user;

GRANT SELECT, INSERT, UPDATE ON effect, subject TO app_user;
