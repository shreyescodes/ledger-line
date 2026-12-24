-- A tenant has exactly one of each system account per currency (DOMAIN.md §4.1, Stage 5). Two PSP
-- clearing accounts would split the money in flight, and neither would return to zero.
CREATE UNIQUE INDEX account_system_type_idx ON account (tenant_id, type, currency)
    WHERE type NOT IN ('CUSTOMER_WALLET', 'MERCHANT');
