-- Failed and undone payments, newest first, for the filter in the dashboard. They are few, and looking
-- for them among all the others would take long. The other states need no index of their own: open
-- payments have payment_open_idx, and nearly all the rest is COMPLETED.
CREATE INDEX payment_failed_idx ON payment (tenant_id, state, id) WHERE state IN ('FAILED', 'COMPENSATED');
