-- For the gauges (Stage 8): how many breaks are open, for all tenants together, and up to which day
-- everything is reconciled. The jobs role may see that much and nothing else about them.
GRANT SELECT (reason, state, opened_at) ON settlement_break TO ${jobs_role};
GRANT SELECT (tenant_id, day, state) ON settlement_day TO ${jobs_role};

CREATE INDEX settlement_break_open_idx ON settlement_break (reason, opened_at) WHERE state <> 'RESOLVED';
