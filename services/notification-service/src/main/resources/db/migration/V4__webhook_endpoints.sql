-- Where merchants want to hear about their payments (Stage 5b, ADR-0035).
CREATE TABLE webhook_endpoint (
    id             uuid        PRIMARY KEY,
    tenant_id      uuid        NOT NULL,
    -- It hears about this account's payments and collect requests, and about nobody else's.
    account_id     uuid        NOT NULL,
    url            text        NOT NULL CHECK (length(url) <= 2048),
    -- GONE: the receiver answered 410. Its webhooks wait until the merchant enables it again.
    state          text        NOT NULL CHECK (state IN ('ACTIVE', 'GONE', 'REMOVED')),
    state_since    timestamptz NOT NULL,
    -- The secret itself isn't stored. It is derived from the service's key, this row's id and this
    -- number, so a copy of the database can't sign anything.
    secret_version integer     NOT NULL CHECK (secret_version >= 1),
    secret_since   timestamptz NOT NULL,
    created_at     timestamptz NOT NULL,
    UNIQUE (tenant_id, id)
);
-- A repeated registration must not make every webhook arrive twice.
CREATE UNIQUE INDEX webhook_endpoint_once_idx ON webhook_endpoint (tenant_id, account_id, url)
    WHERE state <> 'REMOVED';

ALTER TABLE webhook_endpoint ENABLE ROW LEVEL SECURITY;
CREATE POLICY own_tenant ON webhook_endpoint TO ${app_role}
    USING (tenant_id = current_tenant()) WITH CHECK (tenant_id = current_tenant());
CREATE POLICY every_tenant ON webhook_endpoint TO ${jobs_role} USING (true);

-- Not the URL or the account: those of an endpoint never change.
GRANT SELECT, INSERT, UPDATE (state, state_since, secret_version, secret_since) ON webhook_endpoint TO ${app_role};
GRANT SELECT ON webhook_endpoint TO ${jobs_role};
