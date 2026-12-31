-- The tenant-scoped dashboard pages backwards by the time-ordered payment ID.
CREATE INDEX payment_tenant_recent_idx ON payment (tenant_id, id DESC);
