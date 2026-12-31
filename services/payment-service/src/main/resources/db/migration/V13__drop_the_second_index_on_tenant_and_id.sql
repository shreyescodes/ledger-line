-- V12 added an index for the dashboard's list, newest first. UNIQUE (tenant_id, id) of V2 is the same
-- index, and Postgres reads it backwards. The second one only made every change of a payment dearer.
DROP INDEX payment_tenant_recent_idx;
