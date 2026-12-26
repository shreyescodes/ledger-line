-- For finding transactions by day and by reference (Stage 6, ADR-0024). Reconciliation reads a whole
-- day, and looks for its own postings before it repeats one.
CREATE INDEX ledger_transaction_recorded_idx ON ledger_transaction (tenant_id, recorded_at, id);
CREATE INDEX ledger_transaction_reference_idx ON ledger_transaction (tenant_id, reference)
    WHERE reference IS NOT NULL;
