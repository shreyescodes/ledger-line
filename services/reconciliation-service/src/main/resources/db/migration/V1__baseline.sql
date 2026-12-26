-- Baseline for the reconciliation database.
-- New sessions in this database run in UTC (invariant I10).
ALTER DATABASE ${flyway:database} SET timezone TO 'UTC';
