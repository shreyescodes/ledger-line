-- Payment addresses such as alice@acme (Stage 5b, ADR-0033). An address can be somebody's phone
-- number. So it is stored here and nowhere else: not in the ledger, in events or in the audit log.
CREATE TABLE payment_address (
    id          uuid        PRIMARY KEY,
    tenant_id   uuid        NOT NULL,
    address     text        NOT NULL CHECK (address ~ '^[a-z0-9][a-z0-9._-]{1,63}@[a-z][a-z0-9]{1,31}$'),
    -- An account in the ledger's database.
    account_id  uuid        NOT NULL,
    created_at  timestamptz NOT NULL,
    -- Given up. The row stays, because the address must never lead to somebody else's account.
    released_at timestamptz CHECK (released_at >= created_at),
    UNIQUE (tenant_id, id),
    UNIQUE (tenant_id, address)
);
CREATE INDEX payment_address_account_idx ON payment_address (tenant_id, account_id);

ALTER TABLE payment_address ENABLE ROW LEVEL SECURITY;
CREATE POLICY own_tenant ON payment_address TO ${app_role}
    USING (tenant_id = current_tenant()) WITH CHECK (tenant_id = current_tenant());
CREATE POLICY every_tenant ON payment_address TO ${jobs_role} USING (true);

-- No right to change the address or its account, and none to delete the row.
GRANT SELECT, INSERT, UPDATE (released_at) ON payment_address TO ${app_role};
