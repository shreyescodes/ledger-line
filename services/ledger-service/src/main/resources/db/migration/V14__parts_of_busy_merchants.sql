-- A busy merchant has the same problem as the account for fees: all payments to it wait for one balance
-- row. So a merchant's account can have parts too, if somebody asks for them (ADR-0048).
ALTER TABLE account
    -- Among how many parts postings are shared, counting the account itself. The number can go down: then
    -- the parts that are no longer drawn keep their balance.
    ADD COLUMN parts smallint NOT NULL DEFAULT 1,
    DROP CONSTRAINT only_fees_have_parts,
    ADD CONSTRAINT only_fees_and_merchants_have_parts
        CHECK ((part_of IS NULL AND parts = 1) OR type IN ('FEE_REVENUE', 'MERCHANT')),
    ADD CONSTRAINT parts_are_counted CHECK (parts BETWEEN 1 AND 16 AND (part_of IS NULL OR parts = 1));

UPDATE account whole SET parts = 1 + (SELECT count(*) FROM account part WHERE part.part_of = whole.id)
WHERE EXISTS (SELECT 1 FROM account part WHERE part.part_of = whole.id);

GRANT UPDATE (parts) ON account TO ${app_role};

-- Before a hold is placed on an account with parts, their money is collected on one balance. That moves
-- nothing in or out of the account, so it isn't a TRANSFER.
ALTER TABLE ledger_transaction DROP CONSTRAINT ledger_transaction_type_check;
ALTER TABLE ledger_transaction ADD CONSTRAINT ledger_transaction_type_check
    CHECK (type IN ('TRANSFER', 'PAYMENT', 'TOP_UP', 'REFUND', 'PAYOUT', 'CHARGEBACK', 'DISPUTE_FEE', 'SETTLEMENT',
                    'ADJUSTMENT', 'REVERSAL', 'CONSOLIDATION'));
