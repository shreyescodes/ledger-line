-- Every payment with a fee writes to the tenant's one account for fees, so all of them wait for its
-- balance row. The account can now have parts: accounts like any other, each with its own balance and
-- history. A posting to the first account goes to one of them (ADR-0047).
ALTER TABLE account
    ADD COLUMN part_of uuid,
    ADD COLUMN part    smallint,
    -- Only fees. Nothing waits for their balance to reach zero, and no rule keeps it above zero.
    ADD CONSTRAINT only_fees_have_parts CHECK (part_of IS NULL OR type = 'FEE_REVENUE'),
    ADD CONSTRAINT parts_are_numbered CHECK ((part_of IS NULL) = (part IS NULL) AND part BETWEEN 1 AND 15),
    ADD CONSTRAINT part_of_the_same_books
        FOREIGN KEY (part_of, tenant_id, currency) REFERENCES account (id, tenant_id, currency);

CREATE UNIQUE INDEX account_part_idx ON account (part_of, part) WHERE part_of IS NOT NULL;

-- Still one of each system account, not counting parts.
DROP INDEX account_system_type_idx;
CREATE UNIQUE INDEX account_system_type_idx ON account (tenant_id, type, currency)
    WHERE type NOT IN ('CUSTOMER_WALLET', 'MERCHANT') AND part_of IS NULL;
