-- For reconciliation (Stage 6, ADR-0027).

-- A settlement line that lost our payment id still has the PSP's own reference.
CREATE INDEX payment_psp_ref_idx ON payment (tenant_id, psp_ref) WHERE psp_ref IS NOT NULL;

-- Payments the saga stopped asking about, which wait for a settlement file to tell.
CREATE INDEX payment_escalated_idx ON payment (tenant_id, id)
    WHERE state = 'PSP_UNKNOWN' AND escalated_at IS NOT NULL;
